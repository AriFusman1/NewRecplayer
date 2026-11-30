package com.pcapplayer.autotag.job;

import com.fasterxml.jackson.databind.JsonNode;
import com.pcapplayer.autotag.archive.ArchiveObject;
import com.pcapplayer.autotag.archive.ArchiveService;
import com.pcapplayer.autotag.archive.FileNameTime;
import com.pcapplayer.autotag.archive.TimeSpan;
import com.pcapplayer.autotag.rules.TagRule;
import com.pcapplayer.common.Json;
import com.pcapplayer.common.Strings;
import com.pcapplayer.errorHandling.ApiException;
import com.pcapplayer.icd.model.IcdDefinition;
import com.pcapplayer.icd.tree.IcdTreeBuilder;
import com.pcapplayer.pcapProcessing.extract.ExtractionSettings;
import com.pcapplayer.recordManagement.model.Category;
import com.pcapplayer.recordManagement.repository.CatalogRepository;
import com.pcapplayer.recordManagement.service.CatalogService;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Stream;

/**
 * Auto-tagging jobs: creating them (with the batch limit), receiving local uploads, the queue,
 * cancelling, and the list of past jobs.
 * <p>
 * <b>Queue.</b> At most {@code maxConcurrentJobs} jobs run at once (a fixed pool, so the others wait
 * in FIFO order as PENDING). <b>Temp files.</b> Each job has a folder under {@code workDir/tagjobs/}:
 * uploaded files and the workers' decompressed copies. It is deleted when the job ends, fails or is
 * cancelled, and the whole tree is cleared at start-up. <b>Restarts.</b> A job that was not finished
 * when the server stopped is marked FAILED ("interrupted") at start-up; jobs are not resumed.
 * <p>
 * <b>Several pods.</b> A job runs on the pod that created it ({@link TagJob#ownerPod}). Uploads, start and cancel
 * reaching another pod are sent to that pod ({@link JobCluster}); everyone sees its progress through the shared
 * catalog. A job whose pod died is failed ("interrupted") by the others.
 */
public class TagJobService {

    private static final Logger LOG = Logger.getLogger(TagJobService.class.getName());
    static final String INTERRUPTED = "interrupted";
    static final String UPLOAD_ABANDONED = "upload abandoned";

    /**
     * @param uploadExpireMs       a job still UPLOADING after this long is failed and its files deleted
     * @param eventArchiveMarginUs an event scan of an archive folder pre-selects the objects whose LastModified is within
     *                             the event's range widened by this much on both sides
     */
    public record Settings(int maxFilesPerRun, int workers, int maxConcurrentJobs, double floatTolerance, Path workDir,
                           long uploadExpireMs, long eventArchiveMarginUs) {
    }

    /**
     * A new job.
     *
     * @param files  for local sources: the files the browser will upload, in order
     * @param keys   for ARCHIVE_FILES: the chosen keys
     * @param folder for folder sources: the folder (archive prefix, or the local folder's name for display)
     * @param fromUs time span start (epoch µs, inclusive); with toUs, for folder sources
     * @param purpose     null = TAG
     * @param eventFromUs for an event scan: the event's start (epoch µs); with eventToUs
     * @param relevantPartsOnly save each matched file as one record per part with relevant data (null = no)
     * @param fileNameTimePattern for an archive folder: how to read capture times from file names ({@link FileNameTime});
     *                            null = the configured pattern, blank = none (S3 LastModified)
     * @param matchRanges one record per stretch where the rules matched (auto-tagging only; not with relevantPartsOnly)
     * @param perPort     a file with several ports gives records per port (auto-tagging only; not with relevantPartsOnly)
     */
    public record CreateRequest(String categoryId, List<String> ruleIds, boolean evaluateOnly, ESourceKind kind,
                                List<JobInput> files, List<String> keys, String folder, boolean recursive, Long fromUs, Long toUs,
                                String createdBy, EJobPurpose purpose, Long eventFromUs, Long eventToUs, Boolean relevantPartsOnly,
                                String fileNameTimePattern, MatchRanges matchRanges, Boolean perPort) {

        /** Not per port. */
        public CreateRequest(String categoryId, List<String> ruleIds, boolean evaluateOnly, ESourceKind kind,
                             List<JobInput> files, List<String> keys, String folder, boolean recursive, Long fromUs, Long toUs,
                             String createdBy, EJobPurpose purpose, Long eventFromUs, Long eventToUs, Boolean relevantPartsOnly,
                             String fileNameTimePattern, MatchRanges matchRanges) {
            this(categoryId, ruleIds, evaluateOnly, kind, files, keys, folder, recursive, fromUs, toUs, createdBy, purpose,
                    eventFromUs, eventToUs, relevantPartsOnly, fileNameTimePattern, matchRanges, null);
        }

        /** Without cutting by the rules' matches. */
        public CreateRequest(String categoryId, List<String> ruleIds, boolean evaluateOnly, ESourceKind kind,
                             List<JobInput> files, List<String> keys, String folder, boolean recursive, Long fromUs, Long toUs,
                             String createdBy, EJobPurpose purpose, Long eventFromUs, Long eventToUs, Boolean relevantPartsOnly,
                             String fileNameTimePattern) {
            this(categoryId, ruleIds, evaluateOnly, kind, files, keys, folder, recursive, fromUs, toUs, createdBy, purpose,
                    eventFromUs, eventToUs, relevantPartsOnly, fileNameTimePattern, null, null);
        }

        /** With the configured file-name pattern. */
        public CreateRequest(String categoryId, List<String> ruleIds, boolean evaluateOnly, ESourceKind kind,
                             List<JobInput> files, List<String> keys, String folder, boolean recursive, Long fromUs, Long toUs,
                             String createdBy, EJobPurpose purpose, Long eventFromUs, Long eventToUs, Boolean relevantPartsOnly) {
            this(categoryId, ruleIds, evaluateOnly, kind, files, keys, folder, recursive, fromUs, toUs, createdBy, purpose,
                    eventFromUs, eventToUs, relevantPartsOnly, null);
        }

        EJobPurpose purposeOrTag() {
            return purpose == null ? EJobPurpose.TAG : purpose;
        }
    }

    private final CatalogRepository repo;
    private final CatalogService catalog;
    private final ArchiveService archive;
    private final Settings settings;
    private final Clock clock;
    private final Path jobsDir;
    private final TagJobRunner runner;
    private final ExecutorService queue;
    private final Map<String, LiveJob> live = new ConcurrentHashMap<>();
    private final JobCluster cluster;

    public TagJobService(CatalogRepository repo, CatalogService catalog, ArchiveService archive, ExtractionSettings extraction,
                         Settings settings, Clock clock) {
        this(repo, catalog, archive, extraction, settings, clock, JobCluster.NONE);
    }

    /** @param cluster the other pods ({@link JobCluster#NONE} with one pod) */
    public TagJobService(CatalogRepository repo, CatalogService catalog, ArchiveService archive, ExtractionSettings extraction,
                         Settings settings, Clock clock, JobCluster cluster) {
        this.cluster = cluster;
        this.repo = repo;
        this.catalog = catalog;
        this.archive = archive;
        this.settings = settings;
        this.clock = clock;
        this.jobsDir = settings.workDir().resolve("tagjobs");
        FileTagger tagger = new FileTagger(extraction, catalog.records(), catalog.taxonomy(), catalog.icds(), new Object(), clock);
        this.runner = new TagJobRunner(tagger, settings.workers(), settings.floatTolerance(), clock);
        this.queue = Executors.newFixedThreadPool(settings.maxConcurrentJobs(), task -> {
            Thread thread = new Thread(task, "tag-job");
            thread.setDaemon(true);
            return thread;
        });
    }

    public int maxFilesPerRun() {
        return settings.maxFilesPerRun();
    }

    // ------------------------------------------------------------------ start-up

    /** After the catalog is loaded: unfinished jobs from before a restart become FAILED, and old temp files go. */
    public void recoverInterrupted() {
        deleteTree(jobsDir);

        for (TagJob job : repo.tagJobs()) {
            if (job.status().finished() || live.containsKey(job.id()) || runsElsewhere(job)) continue;
            save(job.withStatus(ETagJobStatus.FAILED, INTERRUPTED, job.startedAtMs(), clock.millis()));
        }
    }

    // ------------------------------------------------------------------ create / upload / start / cancel

    public TagJob create(CreateRequest request) {
        if (request == null || request.kind() == null) throw ApiException.badRequest("TAGJOB_SOURCE_REQUIRED", "Choose where the files come from");
        Category category = request.categoryId() == null ? null : repo.category(request.categoryId());
        if (category == null) throw ApiException.notFound("Category");
        EJobPurpose purpose = request.purposeOrTag();
        EventScan event = purpose == EJobPurpose.EVENT_SCAN ? eventScanOf(request) : null;
        checkMatchRanges(request, event);
        // an event scan needs no rules, and without a category ICD it detects each file's ICD
        IcdDefinition icd = event != null ? catalog.icds().find(category.icdId()) : icdOf(category);
        List<TagRule> rules = event != null ? List.of()
                : catalog.tagRules().rulesForRun(category.id(), request.ruleIds(), IcdTreeBuilder.of(icd));
        TimeSpan span = event != null ? widened(event) : span(request);
        List<JobInput> inputs = inputsOf(request, span);
        if (inputs.isEmpty()) throw ApiException.unprocessable("TAGJOB_NO_FILES", "The selection contains no files");

        if (inputs.size() > settings.maxFilesPerRun()) {
            throw ApiException.unprocessable("TAGJOB_TOO_MANY_FILES", Map.of("count", inputs.size(), "max", settings.maxFilesPerRun()),
                    "Too many files for one run");
        }
        TagJobSource source = new TagJobSource(request.kind(), Strings.blankToNull(request.folder()), request.recursive(),
                span == null ? null : span.startUs(), span == null ? null : span.endUs());
        long bytes = inputs.stream().mapToLong(JobInput::size).sum();
        ETagJobStatus status = request.kind().local() ? ETagJobStatus.UPLOADING : ETagJobStatus.PENDING;
        TagJob job = new TagJob(UUID.randomUUID().toString(), category.id(), category.name(), icd == null ? null : icd.id(), source,
                rules, event == null && request.evaluateOnly(), Strings.trimToEmpty(request.createdBy()), status, null, 0, bytes, 0,
                clock.millis(), 0, 0, inputs, List.of(), purpose, event, cluster.podId(), Boolean.TRUE.equals(request.relevantPartsOnly()),
                request.matchRanges(), Boolean.TRUE.equals(request.perPort()));
        LiveJob liveJob = new LiveJob(job, jobsDir.resolve(job.id()));

        try {
            Files.createDirectories(liveJob.dir.resolve("in"));
        } catch (IOException e) {
            throw ApiException.internal("TAGJOB_STORAGE", ApiException.reason(e), "Cannot create the job's temp folder");
        }
        live.put(job.id(), liveJob);
        save(job);
        if (!request.kind().local()) enqueue(liveJob);
        return job;
    }

    /** Where the upload of file {@code index} goes. The job must be UPLOADING. */
    public Path uploadTarget(String jobId, int index) {
        LiveJob liveJob = requireLive(jobId);
        TagJob job = liveJob.snapshot();
        if (job.status() != ETagJobStatus.UPLOADING) throw ApiException.conflict("TAGJOB_NOT_UPLOADING", Map.of(), "The job is not receiving files");
        if (index < 0 || index >= job.inputs().size()) throw ApiException.badRequest("TAGJOB_BAD_INDEX", "No such file in the job");
        return uploadedPath(liveJob, index);
    }

    public void fileReceived(String jobId, int index) {
        requireLive(jobId).markUploaded(index);
    }

    /** Local uploads are complete: the job joins the queue. Files that never arrived are FAILED. */
    public TagJob start(String jobId) {
        String owner = remoteOwner(jobId);
        if (owner != null) return fromJson(cluster.forward(owner, "POST", "/internal/tag-jobs/" + jobId + "/start", Map.of()));
        LiveJob liveJob = requireLive(jobId);
        TagJob job = liveJob.update(current -> {
            if (current.status() != ETagJobStatus.UPLOADING) {
                throw ApiException.conflict("TAGJOB_NOT_UPLOADING", Map.of(), "The job is not receiving files");
            }
            return current.withStatus(ETagJobStatus.PENDING, null, 0, 0);
        });
        save(job);
        enqueue(liveJob);
        return job;
    }

    /** Stops the job; finished jobs are left as they are. */
    public TagJob cancel(String jobId) {
        String owner = remoteOwner(jobId);
        if (owner != null) return fromJson(cluster.forward(owner, "POST", "/internal/tag-jobs/" + jobId + "/cancel", Map.of()));
        LiveJob liveJob = live.get(jobId);
        if (liveJob == null) return require(jobId);
        liveJob.cancel();
        TagJob job = liveJob.snapshot();

        if (job.status() == ETagJobStatus.PENDING || job.status() == ETagJobStatus.UPLOADING) {
            // not running: nothing will finish it, so do it here
            deleteTree(liveJob.dir);
            finish(liveJob, new TagJobRunner.Outcome(ETagJobStatus.CANCELLED, null));
            live.remove(jobId);
        }
        return liveJob.snapshot();
    }

    /** Fails jobs whose upload stopped long ago (the browser was closed), and jobs whose pod died. */
    public void purgeAbandoned() {
        long now = clock.millis();

        for (TagJob job : repo.tagJobs()) {
            if (job.status().finished() || live.containsKey(job.id()) || job.ownerPod() == null || cluster.alive(job.ownerPod())) continue;
            save(job.withStatus(ETagJobStatus.FAILED, INTERRUPTED, job.startedAtMs(), now));
        }

        for (LiveJob liveJob : List.copyOf(live.values())) {
            TagJob job = liveJob.snapshot();
            if (job.status() != ETagJobStatus.UPLOADING || now - job.createdAtMs() < settings.uploadExpireMs()) continue;
            liveJob.cancel();
            deleteTree(liveJob.dir);
            finish(liveJob, new TagJobRunner.Outcome(ETagJobStatus.FAILED, UPLOAD_ABANDONED));
            live.remove(job.id());
        }
    }

    // ------------------------------------------------------------------ reads

    /**
     * What auto-tagging can do here, for the UI.
     *
     * @param fileNameTimePattern the archive's configured file-name time pattern (null = none)
     */
    public record Capabilities(boolean archiveConfigured, int maxFilesPerRun, String fileNameTimePattern, String fileNameTimeZone) {
    }

    public Capabilities capabilities() {
        return new Capabilities(archive.configured(), settings.maxFilesPerRun(), archive.defaultPattern(), archive.zone());
    }

    /** How many archive files (and bytes) a selection holds, before the job is created. */
    public ArchiveService.Preview previewArchive(CreateRequest request) {
        if (request == null || request.kind() == null || request.kind().local()) {
            throw ApiException.badRequest("TAGJOB_SOURCE_REQUIRED", "Choose archive files or an archive folder");
        }
        FileNameTime names = archive.names(request.fileNameTimePattern());
        List<ArchiveObject> objects = request.kind() == ESourceKind.ARCHIVE_FILES
                ? archive.selectFiles(request.keys())
                : archive.selectFolder(request.folder(), request.recursive(), span(request), names);
        return archive.preview(objects, names);
    }

    /** Every auto-tagging job, newest first, without per-file details. */
    public List<TagJobSummary> list() {
        return list(EJobPurpose.TAG);
    }

    /** Every job with this purpose, newest first, without per-file details. */
    public List<TagJobSummary> list(EJobPurpose purpose) {
        List<TagJob> jobs = new ArrayList<>(repo.tagJobs());
        jobs.removeIf(job -> job.purpose() != purpose);
        jobs.replaceAll(job -> live.containsKey(job.id()) ? live.get(job.id()).snapshot() : job);
        jobs.sort(Comparator.comparingLong(TagJob::createdAtMs).reversed());
        return jobs.stream().map(TagJobSummary::of).toList();
    }

    /** @param status only results with this status; null for all */
    public TagJob get(String jobId, EFileStatus status) {
        TagJob job = require(jobId);
        if (status == null) return job;
        return job.withResults(job.filesDone(), job.bytesDone(), job.results().stream().filter(result -> result.status() == status).toList());
    }

    // ------------------------------------------------------------------ several pods

    /**
     * The pod running a job that is not this pod's, while it is alive and the job unfinished; null for this pod's
     * jobs (and with one pod).
     */
    public String remoteOwner(String jobId) {
        if (live.containsKey(jobId)) return null;
        TagJob job = repo.tagJob(jobId);
        return job != null && runsElsewhere(job) && !job.status().finished() ? job.ownerPod() : null;
    }

    /** host:port and secret for sending a job's file to the pod that runs it (see {@link #remoteOwner}). */
    public String ownerAddress(String pod) {
        return cluster.addressOf(pod);
    }

    public String clusterSecret() {
        return cluster.secret();
    }

    private boolean runsElsewhere(TagJob job) {
        return job.ownerPod() != null && !job.ownerPod().equals(cluster.podId()) && cluster.alive(job.ownerPod());
    }

    private static TagJob fromJson(JsonNode json) {
        return json == null ? null : Json.MAPPER.convertValue(json, TagJob.class);
    }

    // ------------------------------------------------------------------ helpers

    private void enqueue(LiveJob liveJob) {
        TagJob job = liveJob.snapshot();
        Category category = repo.category(job.categoryId());
        IcdDefinition icd = catalog.icds().find(job.icdId());
        JobFileSource source = job.source().kind().local()
                ? (index, input) -> Files.newInputStream(uploadedPath(liveJob, index))
                : (index, input) -> archive.store().open(input.path());

        queue.submit(() -> {
            TagJobRunner.Outcome outcome;

            try {
                boolean icdMissing = icd == null && (job.purpose() == EJobPurpose.TAG || job.icdId() != null);
                outcome = category == null || icdMissing
                        ? new TagJobRunner.Outcome(ETagJobStatus.FAILED, "the category or its ICD was deleted")
                        : runner.run(liveJob, category.mode(), icd, missingAsFailures(liveJob, source), this::save);
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "Tagging job " + job.id() + " failed", e);
                outcome = new TagJobRunner.Outcome(ETagJobStatus.FAILED, String.valueOf(e.getMessage()));
            }
            // temp files first, then the final status: a finished job never has files left on disk
            deleteTree(liveJob.dir);
            if (outcome != null) finish(liveJob, outcome);
            live.remove(job.id());
        });
    }

    /** A local file the browser never uploaded is reported as a FAILED file, not as an unreadable job. */
    private static JobFileSource missingAsFailures(LiveJob liveJob, JobFileSource source) {
        if (!liveJob.snapshot().source().kind().local()) return source;

        return (index, input) -> {
            if (!liveJob.isUploaded(index)) throw new IOException("the file was not uploaded");
            return source.open(index, input);
        };
    }

    /** @param span for an archive folder: only objects whose time (in the name, else LastModified) is inside it (null = all) */
    private List<JobInput> inputsOf(CreateRequest request, TimeSpan span) {
        return switch (request.kind()) {
            case LOCAL_FILES, LOCAL_FOLDER -> {
                List<JobInput> files = request.files() == null ? List.of() : request.files();
                yield files.stream().filter(file -> file != null && file.size() > 0 && !Strings.isBlank(file.name()))
                        .map(file -> new JobInput(file.name(), Strings.isBlank(file.path()) ? file.name() : file.path(), file.size()))
                        .toList();
            }
            case ARCHIVE_FILES -> toInputs(archive.selectFiles(request.keys()));
            case ARCHIVE_FOLDER -> toInputs(archive.selectFolder(request.folder(), request.recursive(), span,
                    archive.names(request.fileNameTimePattern())));
        };
    }

    private static List<JobInput> toInputs(List<ArchiveObject> objects) {
        return objects.stream().map(object -> new JobInput(object.fileName(), object.key(), object.size())).toList();
    }

    private static TimeSpan span(CreateRequest request) {
        if (request.fromUs() == null && request.toUs() == null) return null;
        long from = request.fromUs() == null ? Long.MIN_VALUE : request.fromUs();
        long to = request.toUs() == null ? Long.MAX_VALUE : request.toUs();
        if (from > to) throw ApiException.unprocessable("INVALID_TIME_RANGE", "The span starts after it ends");
        return new TimeSpan(from, to);
    }

    /** The event's range; an event scan reads the archive only (local files go through the Upload page). */
    /** Cutting by the rules' matches: valid margins and gap, auto-tagging only, and not with relevant parts. */
    private static void checkMatchRanges(CreateRequest request, EventScan event) {
        if (Boolean.TRUE.equals(request.perPort()) && (event != null || Boolean.TRUE.equals(request.relevantPartsOnly()))) {
            throw ApiException.badRequest("INVALID_PER_PORT", "One record per port is for auto-tagging runs without relevant parts");
        }
        MatchRanges ranges = request.matchRanges();
        if (ranges == null) return;

        if (!ranges.valid() || event != null || Boolean.TRUE.equals(request.relevantPartsOnly())) {
            throw ApiException.badRequest("INVALID_MATCH_RANGES",
                    "Margins must be 0 to 3600 seconds and the gap above 0, in an auto-tagging run without relevant parts");
        }
    }

    private static EventScan eventScanOf(CreateRequest request) {
        if (request.kind().local()) throw ApiException.unprocessable("EVENT_SCAN_ARCHIVE_ONLY", "An event scan reads archive files");
        if (request.eventFromUs() == null || request.eventToUs() == null) {
            throw ApiException.unprocessable("TIME_REQUIRED", Map.of("field", "eventFromUs"), "Give the event's start and end");
        }
        if (request.eventFromUs() > request.eventToUs()) throw ApiException.unprocessable("INVALID_TIME_RANGE", "The event starts after it ends");
        return new EventScan(request.eventFromUs(), request.eventToUs());
    }

    /** A file is written when its capture ends, so its LastModified may be a while after the event: widen the range. */
    private TimeSpan widened(EventScan event) {
        long margin = settings.eventArchiveMarginUs();
        return new TimeSpan(event.fromUs() - margin, event.toUs() + margin);
    }

    private IcdDefinition icdOf(Category category) {
        IcdDefinition icd = catalog.icds().find(category.icdId());
        if (icd == null) throw ApiException.unprocessable("NO_ICD", Map.of("category", category.name()), "The category has no ICD");
        return icd;
    }

    private static Path uploadedPath(LiveJob liveJob, int index) {
        return liveJob.dir.resolve("in").resolve(index + ".upload");
    }

    private LiveJob requireLive(String jobId) {
        LiveJob liveJob = live.get(jobId);
        if (liveJob == null) throw ApiException.notFound("TAGJOB_NOT_FOUND", Map.of("id", String.valueOf(jobId)), "No such running job");
        return liveJob;
    }

    private TagJob require(String jobId) {
        LiveJob liveJob = live.get(jobId);
        if (liveJob != null) return liveJob.snapshot();
        TagJob job = repo.tagJob(jobId);
        if (job == null) throw ApiException.notFound("TAGJOB_NOT_FOUND", Map.of("id", String.valueOf(jobId)), "No such job");
        return job;
    }

    /** Storage failures while saving progress are logged; the job goes on (the final save retries). */
    private void save(TagJob job) {
        try {
            repo.putTagJob(job);
        } catch (IOException e) {
            LOG.log(Level.WARNING, "Cannot store tagging job " + job.id(), e);
        }
    }

    private void finish(LiveJob liveJob, TagJobRunner.Outcome outcome) {
        save(liveJob.update(current -> current.withStatus(outcome.status(), outcome.reason(), current.startedAtMs(), clock.millis())));
    }

    static void deleteTree(Path dir) {
        if (!Files.exists(dir)) return;

        try (Stream<Path> paths = Files.walk(dir)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        } catch (IOException | UncheckedIOException e) {
            LOG.log(Level.WARNING, "Cannot delete " + dir, e);
        }
    }
}
