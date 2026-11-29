package com.pcapplayer;

import com.pcapplayer.recordManagement.model.Record;
import com.pcapplayer.cluster.ClusterBatches;
import com.pcapplayer.playback.BatchSharing;
import com.pcapplayer.playback.BatchService;
import com.pcapplayer.autotag.archive.ArchiveService;
import com.pcapplayer.autotag.archive.S3ArchiveStore;
import com.pcapplayer.autotag.job.JobCluster;
import com.pcapplayer.autotag.job.TagJobService;
import com.pcapplayer.cluster.ClusterForwarder;
import com.pcapplayer.cluster.ClusterJobs;
import com.pcapplayer.cluster.ClusterNode;
import com.pcapplayer.cluster.ClusterReplayCoordination;
import com.pcapplayer.cluster.ClusterSessions;
import com.pcapplayer.cluster.ClusterUploads;
import com.pcapplayer.common.Strings;
import com.pcapplayer.configuration.AppConfig;
import com.pcapplayer.configuration.ConfigLoader;
import com.pcapplayer.icd.loading.IcdRegistry;
import com.pcapplayer.pcapProcessing.extract.CachingExtractor;
import com.pcapplayer.pcapProcessing.extract.ExtractionSettings;
import com.pcapplayer.pcapProcessing.extract.MessageExtractor;
import com.pcapplayer.pcapProcessing.summary.CaptureScanner;
import com.pcapplayer.persistence.BlobStore;
import com.pcapplayer.persistence.FileCache;
import com.pcapplayer.persistence.filesystem.FileSystemBlobStore;
import com.pcapplayer.persistence.postgres.CatalogImport;
import com.pcapplayer.persistence.postgres.PostgresChangeListener;
import com.pcapplayer.persistence.postgres.PostgresDatabase;
import com.pcapplayer.persistence.postgres.PostgresDocumentStore;
import com.pcapplayer.persistence.s3.S3BlobStore;
import com.pcapplayer.playback.LocalSessionControl;
import com.pcapplayer.playback.ReplayCoordination;
import com.pcapplayer.playback.ReplayEngine;
import com.pcapplayer.playback.SessionControl;
import com.pcapplayer.playback.model.HistoryEntry;
import com.pcapplayer.recordManagement.repository.BlobDocumentStore;
import com.pcapplayer.recordManagement.repository.CatalogRepository;
import com.pcapplayer.recordManagement.service.CatalogService;
import com.pcapplayer.uploadHandling.UploadService;
import com.pcapplayer.web.ApiServer;
import com.pcapplayer.web.live.LiveHub;
import com.zaxxer.hikari.HikariDataSource;
import io.vertx.core.Vertx;
import io.vertx.core.VertxOptions;

import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.file.Path;
import java.time.Clock;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Entry point: load config, build the services, start HTTP, load metadata from storage (retrying). */
public final class Main {

    private static final Logger LOG = Logger.getLogger(Main.class.getName());

    /** Uploads and parsing run on worker threads and may legitimately take long. */
    private static final long MAX_WORKER_EXECUTE_MINUTES = 30;
    private static final long PURGE_UPLOADS_EVERY_MS = TimeUnit.MINUTES.toMillis(5);
    private static final long METADATA_RETRY_MS = TimeUnit.SECONDS.toMillis(5);

    /** On shutdown, time for stopped items to write their history entries. */
    private static final long SHUTDOWN_GRACE_MS = TimeUnit.SECONDS.toMillis(1);

    private Main() {
    }

    public static void main(String[] args) throws Exception {
        AppConfig config = ConfigLoader.load(System.getenv());
        Path work = Path.of(config.workDir());

        BlobStore store = createBlobStore(config);
        ExtractionSettings extractionSettings = extractionSettings(config);
        HikariDataSource dataSource = config.database().configured() ? PostgresDatabase.open(config.database()) : null;
        PostgresDocumentStore postgres = dataSource == null ? null : new PostgresDocumentStore(dataSource);
        CatalogRepository repo = postgres == null ? new CatalogRepository(store, config.history().size())
                : new CatalogRepository(postgres, store, config.history().size());
        FileCache cache = new FileCache(store, work.resolve("cache"), config.cache().maxBytes());
        UploadService uploads = new UploadService(work.resolve("uploads"), new CaptureScanner(extractionSettings),
                TimeUnit.MINUTES.toMillis(config.upload().expireMinutes()));
        CachingExtractor extractor = new CachingExtractor(new MessageExtractor(extractionSettings)::extract,
                config.extraction().cacheMaxBytes());

        // The catalog notifies the hub of changes, and the hub stores history in the catalog.
        AtomicReference<LiveHub> hubRef = new AtomicReference<>();
        CatalogService catalog = new CatalogService(repo, uploads, cache, extractor, IcdRegistry.withBuiltIns(),
                config.histogram().maxBins(), Math.max(1, config.events().maxRecords()), Clock.systemUTC(),
                () -> hubRef.get().catalogChanged());
        LiveHub hub = new LiveHub(entry -> storeHistory(catalog, entry));
        hubRef.set(hub);
        ClusterNode cluster = dataSource == null ? null : new ClusterNode(dataSource, podId(config), advertisedAddress(config));
        if (cluster != null) cluster.start();
        ReplayEngine engine = new ReplayEngine(catalog.scriptSource(), hub,
                new ReplayEngine.Settings(config.replay().connectTimeoutMs(), config.replay().maxActiveReplays(),
                        config.replay().groupConnectTimeoutMs(), config.replay().tcpKeepTrying(),
                        config.replay().tcpRetryIntervalMs()),
                cluster == null ? ReplayCoordination.NONE : new ClusterReplayCoordination(cluster));
        ClusterSessions clusterSessions = cluster == null ? null : new ClusterSessions(cluster, engine, hub, new ClusterForwarder(cluster));
        SessionControl sessions = clusterSessions == null ? new LocalSessionControl(engine) : clusterSessions;
        if (clusterSessions != null) clusterSessions.start();

        ArchiveService archive = new ArchiveService(config.archiveS3().configured() ? new S3ArchiveStore(config.archiveS3()) : null,
                config.autoTag().maxFilesPerRun(), config.archiveS3().fileNameTimePattern(), config.archiveS3().fileNameTimeZone());
        TagJobService tagJobs = new TagJobService(repo, catalog, archive, extractionSettings,
                new TagJobService.Settings(config.autoTag().maxFilesPerRun(), Math.max(1, config.autoTag().workers()),
                        Math.max(1, config.autoTag().maxConcurrentJobs()), config.autoTag().floatTolerance(), work,
                        TimeUnit.MINUTES.toMillis(config.upload().expireMinutes()),
                        TimeUnit.MINUTES.toMicros(Math.max(0, config.events().archiveMarginMinutes()))),
                Clock.systemUTC(), cluster == null ? JobCluster.NONE : new ClusterJobs(cluster, new ClusterForwarder(cluster)));
        if (cluster != null) uploads.share(new ClusterUploads(cluster));
        BatchService batches = new BatchService(engine, recordId -> {
            Record record = repo.record(recordId);
            return record == null ? null : record.name();
        }, cluster == null ? BatchSharing.NONE : new ClusterBatches(cluster, new ClusterForwarder(cluster)), BatchService.Settings.defaults(),
                Clock.systemUTC());

        Vertx vertx = Vertx.vertx(new VertxOptions()
                .setMaxWorkerExecuteTime(MAX_WORKER_EXECUTE_MINUTES).setMaxWorkerExecuteTimeUnit(TimeUnit.MINUTES));
        hub.start(vertx, sessions);
        AtomicBoolean ready = new AtomicBoolean();
        startHttp(vertx, config, new ApiServer.Services(catalog, uploads, cache, engine, hub, store, ready::get,
                tagJobs, archive, sessions, cluster, batches));
        schedulePurge(vertx, uploads, tagJobs);
        loadMetadata(vertx, repo, catalog, ready, tagJobs, postgres == null ? () -> { } : () -> {
            CatalogImport.importIfEmpty(postgres, new BlobDocumentStore(store));
            // other pods' writes reach this pod's memory and its viewers
            new PostgresChangeListener(dataSource, postgres, () -> refreshCatalog(repo, hub)).start();
        });
        registerShutdownHook(vertx, engine, batches, cluster);
    }

    private static BlobStore createBlobStore(AppConfig config) throws IOException {
        if ("filesystem".equalsIgnoreCase(config.storage().type())) {
            return new FileSystemBlobStore(Path.of(config.storage().filesystemRoot()));
        }
        AppConfig.S3 s3 = config.s3();
        return new S3BlobStore(new S3BlobStore.Settings(s3.endpoint(), s3.region(), s3.bucket(),
                s3.accessKey(), s3.secretKey(), s3.pathStyle(), s3.prefix()));
    }

    private static ExtractionSettings extractionSettings(AppConfig config) {
        return new ExtractionSettings(
                TimeUnit.MILLISECONDS.toNanos(config.extraction().fragmentTimeoutMs()),
                TimeUnit.MILLISECONDS.toNanos(config.extraction().tcpGapTimeoutMs()),
                TimeUnit.MILLISECONDS.toNanos(config.extraction().udpDuplicateWindowMs()));
    }

    /** History is best effort: a storage failure must not break the replay that produced the entry. */
    private static void storeHistory(CatalogService catalog, HistoryEntry entry) {
        try {
            catalog.addHistory(entry);
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "Could not store history entry", e);
        }
    }

    private static void startHttp(Vertx vertx, AppConfig config, ApiServer.Services services) {
        ApiServer.start(vertx, config.server().host(), config.server().port(), services)
                .onSuccess(server -> LOG.info("PCAP Player listening on " + config.server().host() + ":" + server.actualPort()))
                .onFailure(e -> {
                    LOG.log(Level.SEVERE, "HTTP server failed to start", e);
                    System.exit(1);
                });
    }

    private static void schedulePurge(Vertx vertx, UploadService uploads, TagJobService tagJobs) {
        vertx.setPeriodic(PURGE_UPLOADS_EVERY_MS, id -> vertx.executeBlocking(() -> {
            uploads.purgeExpired();
            tagJobs.purgeAbandoned();
            return null;
        }, false));
    }

    /** Readiness stays DOWN until the metadata is loaded; retries periodically (storage may start later). */
    /** The pod's id in the cluster: configured, else the host name and the port (two local instances differ). */
    private static String podId(AppConfig config) {
        if (!Strings.isBlank(config.cluster().podId())) return config.cluster().podId().trim();
        String host = Strings.blankToNull(System.getenv("HOSTNAME"));

        if (host == null) {
            try {
                host = InetAddress.getLocalHost().getHostName();
            } catch (UnknownHostException e) {
                host = "pod";
            }
        }
        return host + ":" + config.server().port();
    }

    /** Where the other pods reach this one: configured host, else env POD_IP, else this host's address; with the port. */
    private static String advertisedAddress(AppConfig config) {
        String host = Strings.blankToNull(config.cluster().advertiseAddress());
        if (host == null) host = Strings.blankToNull(System.getenv("POD_IP"));

        if (host == null) {
            try {
                host = InetAddress.getLocalHost().getHostAddress();
            } catch (UnknownHostException e) {
                host = "127.0.0.1";
            }
        }
        return host + ":" + config.server().port();
    }

    /** Work done once before the first load (moving the catalog into PostgreSQL, starting its change listener). */
    @FunctionalInterface
    private interface BeforeLoad {
        void run() throws IOException;
    }

    private static void refreshCatalog(CatalogRepository repo, LiveHub hub) {
        try {
            if (repo.refresh() > 0) hub.catalogChanged();
        } catch (IOException e) {
            LOG.log(Level.WARNING, "Cannot read catalog changes", e);
        }
    }

    private static void loadMetadata(Vertx vertx, CatalogRepository repo, CatalogService catalog, AtomicBoolean ready,
                                     TagJobService tagJobs, BeforeLoad beforeLoad) {
        vertx.executeBlocking(() -> {
            beforeLoad.run();
            repo.load();
            catalog.timeFix().migrateToIcds(); // profiles saved per category belong to their ICD now
            tagJobs.recoverInterrupted(); // jobs cut off by a restart become FAILED
            return null;
        }, false).onComplete(result -> {
            if (result.succeeded()) {
                ready.set(true);
            } else {
                LOG.warning("Loading metadata failed, retrying in " + METADATA_RETRY_MS + " ms: " + result.cause().getMessage());
                vertx.setTimer(METADATA_RETRY_MS, id -> loadMetadata(vertx, repo, catalog, ready, tagJobs, beforeLoad));
            }
        });
    }

    private static void registerShutdownHook(Vertx vertx, ReplayEngine engine, BatchService batches, ClusterNode cluster) {
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            batches.shutdown("server shutdown"); // no next batch starts while the replays stop
            if (!engine.shutdown("server shutdown", SHUTDOWN_GRACE_MS)) {
                LOG.warning("Some replays had not ended " + SHUTDOWN_GRACE_MS + " ms after being stopped");
            }
            if (cluster != null) cluster.stop(); // leave the cluster at once instead of after the dead timeout
            vertx.close();
        }));
    }
}
