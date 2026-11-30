package com.pcapplayer.sensorTimeline;

import com.pcapplayer.autotag.archive.ArchiveObject;
import com.pcapplayer.autotag.archive.ArchiveService;
import com.pcapplayer.autotag.archive.FileNameTime;
import com.pcapplayer.autotag.archive.TimeSpan;
import com.pcapplayer.errorHandling.ApiException;
import com.pcapplayer.icd.model.IcdDefinition;
import com.pcapplayer.pcapProcessing.capture.OpenedPcap;
import com.pcapplayer.pcapProcessing.extract.MessageExtractor;
import com.pcapplayer.pcapProcessing.script.EConnectionMode;
import com.pcapplayer.pcapProcessing.summary.CaptureScanner;
import com.pcapplayer.pcapProcessing.summary.CaptureSummary;
import com.pcapplayer.recordManagement.model.Category;
import com.pcapplayer.recordManagement.model.Event;
import com.pcapplayer.recordManagement.model.Record;
import com.pcapplayer.recordManagement.service.EventService;
import com.pcapplayer.recordManagement.service.IcdService;
import com.pcapplayer.recordManagement.service.RecordService;
import com.pcapplayer.recordManagement.service.TaxonomyService;
import com.pcapplayer.uploadHandling.UploadService;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * The sensors timeline over the archive: the server folders (names starting with the configured prefix, e.g.
 * {@code paz-opr01/}) and every pcap below them in a time range, each read once for its packets per port. A sensor is
 * a server and a port ({@code paz-opr03:5001}). A window can be cut into a named event: each chosen sensor's files in
 * the window are stored and become records of the sensor's category (remembered for next time), playing only its port.
 */
public class ArchiveTimelineService {

    private static final int READERS = 4;

    /**
     * One sensor's packets per bin.
     *
     * @param sensor       "server:port"
     * @param categoryId   the category it belongs to, or null when not chosen yet
     */
    public record Line(String server, int port, String sensor, String categoryId, String categoryName, long packets, long[] counts) {
    }

    /**
     * @param files      the archive files read for the range
     * @param unreadable files that are not readable pcaps
     */
    public record Timeline(long fromUs, long toUs, long binUs, List<String> servers, List<Line> lines, int files, int unreadable) {
    }

    /**
     * @param bins  null = {@value TimeBins#DEFAULT_COUNT}
     * @param icdId message types: only the sensors whose remembered category has this ICD; null = all
     */
    public record TimelineRequest(Long fromUs, Long toUs, Integer bins, String icdId) {

        public TimelineRequest(Long fromUs, Long toUs, Integer bins) {
            this(fromUs, toUs, bins, null);
        }
    }

    /** One message type of one archive sensor, decoded with its category's ICD, and its messages per bin. */
    public record MessageLine(String server, int port, String sensor, String categoryId, String categoryName, String icdId, long opcode,
                              String name, long messages, long[] counts) {
    }

    /**
     * @param decoded    archive files with a sensor to decode in the range
     * @param withoutIcd sensors in the range not decoded: no category chosen yet, or one without an ICD
     */
    public record MessageTimeline(long fromUs, long toUs, long binUs, List<String> servers, List<MessageLine> lines, int files,
                                  int decoded, int withoutIcd) {
    }

    /** A sensor to cut, and the category its records go to (remembered for the sensor). */
    public record Sensor(String server, int port, String categoryId) {
    }

    public record CutRequest(String name, String description, Long fromUs, Long toUs, List<Sensor> sensors, String createdBy) {
    }

    /**
     * @param serverFolderPrefix the server folders' names start with this (e.g. "paz-opr")
     * @param maxFiles           a range with more archive files than this is refused
     * @param marginUs           files are first chosen by the time in their names, from this much before the range
     */
    public record Settings(String serverFolderPrefix, int maxFiles, long marginUs, Path workDir) {
    }

    private final ArchiveService archive;
    private final ArchiveSummaries summaries;
    private final RecordService records;
    private final EventService events;
    private final TaxonomyService taxonomy;
    private final UploadService uploads;
    private final IcdService icds;
    private final ArchiveMessageCounts messageCounts;
    private final Settings settings;

    private final ExecutorService readers = Executors.newFixedThreadPool(READERS, task -> {
        Thread thread = new Thread(task, "archive-timeline");
        thread.setDaemon(true);
        return thread;
    });

    public ArchiveTimelineService(ArchiveService archive, CaptureScanner scanner, MessageExtractor extractor, RecordService records,
                                  EventService events, TaxonomyService taxonomy, UploadService uploads, IcdService icds, Settings settings) {
        this.archive = archive;
        this.summaries = archive.configured() ? new ArchiveSummaries(archive.store(), scanner, settings.workDir().resolve("archive-summaries")) : null;
        this.messageCounts = summaries == null ? null
                : new ArchiveMessageCounts(summaries, extractor, settings.workDir().resolve("archive-messages"));
        this.icds = icds;
        this.records = records;
        this.events = events;
        this.taxonomy = taxonomy;
        this.uploads = uploads;
        this.settings = settings;
    }

    // ------------------------------------------------------------------ timeline

    public Timeline timeline(TimelineRequest request) {
        TimeBins bins = TimeBins.of(request.fromUs(), request.toUs(), request.bins());
        List<String> servers = servers();
        List<ServerFile> files = files(servers, bins.fromUs(), bins.toUs());
        Map<String, Category> categories = new LinkedHashMap<>();
        Map<String, long[]> counts = new LinkedHashMap<>();
        int unreadable = 0;

        for (ServerFile file : files) {
            if (file.summary() == null) {
                unreadable++;
                continue;
            }
            if (overlaps(file.summary(), bins)) addPackets(file, bins, categories, counts);
        }
        List<Line> lines = new ArrayList<>();

        for (Map.Entry<String, long[]> entry : counts.entrySet()) {
            long packets = Arrays.stream(entry.getValue()).sum();
            if (packets == 0) continue;
            String sensor = entry.getKey();
            Category category = categories.get(sensor);
            lines.add(new Line(serverOf(sensor), portOf(sensor), sensor, category == null ? null : category.id(),
                    category == null ? null : category.name(), packets, entry.getValue()));
        }
        lines.sort(Comparator.comparing(Line::server).thenComparingInt(Line::port));
        return new Timeline(bins.fromUs(), bins.toUs(), bins.binUs(), servers, lines, files.size(), unreadable);
    }

    /** Adds a file's packets per sensor (from its summary) into the graph's bins. */
    private void addPackets(ServerFile file, TimeBins bins, Map<String, Category> categories, Map<String, long[]> counts) {
        CaptureSummary summary = file.summary();

        for (CaptureSummary.Endpoint endpoint : summary.endpoints()) {
            String sensor = sensorOf(file.server(), endpoint.port());
            Category category = categories.computeIfAbsent(sensor, taxonomy::categoryOfSensor);
            if (!sensorSide(endpoint, category) || endpoint.counts() == null) continue;
            long[] line = counts.computeIfAbsent(sensor, key -> new long[bins.count()]);

            for (int i = 0; i < endpoint.counts().length; i++) {
                int bin = bins.indexOf(summary.startUs() + (endpoint.binFrom() + i) * summary.binUs());
                if (bin >= 0) line[bin] += endpoint.counts()[i];
            }
        }
    }

    // ------------------------------------------------------------------ message types

    /**
     * The message types of every archive sensor in the range, decoded with the ICD of the category remembered for it:
     * a line per sensor and type. Sensors with no category yet, or a category without an ICD, are not decoded (and
     * counted). Each file is decoded once per port and ICD and kept ({@link ArchiveMessageCounts}).
     */
    public MessageTimeline messages(TimelineRequest request) {
        TimeBins bins = TimeBins.of(request.fromUs(), request.toUs(), request.bins());
        String icdFilter = request.icdId() == null || request.icdId().isBlank() ? null : request.icdId();
        List<String> servers = servers();
        List<ServerFile> files = files(servers, bins.fromUs(), bins.toUs());
        Map<String, Category> categories = new LinkedHashMap<>();
        Map<String, MessageTypeLine> lines = new TreeMap<>();
        Set<String> withoutIcd = new TreeSet<>();
        int decoded = 0;

        for (ServerFile file : files) {
            if (file.summary() == null || !overlaps(file.summary(), bins)) continue;
            PortsToDecode ports = portsToDecode(file, icdFilter, categories, withoutIcd);
            if (ports.jobs().isEmpty()) continue;
            decoded++;
            addMessageTypes(file, ports, bins, lines);
        }
        List<MessageLine> result = lines.values().stream()
                .filter(line -> line.total() > 0)
                .map(line -> new MessageLine(line.server(), line.port(), line.sensor(), line.category().id(), line.category().name(),
                        line.category().icdId(), line.opcode(), line.name(), line.total(), line.counts()))
                .toList();
        return new MessageTimeline(bins.fromUs(), bins.toUs(), bins.binUs(), servers, result, files.size(), decoded, withoutIcd.size());
    }

    /** A file's sensors to decode, each with its category's ICD; {@code categoryOfPort} gives the category of each port. */
    private record PortsToDecode(List<ArchiveMessageCounts.PortJob> jobs, Map<Integer, Category> categoryOfPort) {
    }

    /**
     * The file's sensors that can be decoded: their remembered category has an ICD (the one asked for, when filtered).
     * Sensors without one are added to {@code withoutIcd} (unless filtering by ICD, where they simply do not match).
     */
    private PortsToDecode portsToDecode(ServerFile file, String icdFilter, Map<String, Category> categories, Set<String> withoutIcd) {
        List<ArchiveMessageCounts.PortJob> jobs = new ArrayList<>();
        Map<Integer, Category> categoryOfPort = new LinkedHashMap<>();

        for (CaptureSummary.Endpoint endpoint : file.summary().endpoints()) {
            String sensor = sensorOf(file.server(), endpoint.port());
            Category category = categories.computeIfAbsent(sensor, taxonomy::categoryOfSensor);
            if (!sensorSide(endpoint, category) || categoryOfPort.containsKey(endpoint.port())) continue;
            IcdDefinition icd = category == null || category.icdId() == null ? null : icds.find(category.icdId());

            if (icd == null) {
                if (icdFilter == null) withoutIcd.add(sensor);
                continue;
            }
            if (icdFilter != null && !icdFilter.equals(icd.id())) continue;
            jobs.add(new ArchiveMessageCounts.PortJob(endpoint.port(), category.mode(), icd));
            categoryOfPort.put(endpoint.port(), category);
        }
        return new PortsToDecode(jobs, categoryOfPort);
    }

    /** Adds the file's decoded messages, per sensor and type, into the graph's lines (keyed so they sort by server, port, type). */
    private void addMessageTypes(ServerFile file, PortsToDecode ports, TimeBins bins, Map<String, MessageTypeLine> lines) {
        Map<Integer, List<ArchiveMessageCounts.TypeSlots>> byPort = messageCounts.counts(file.object(), file.summary(), ports.jobs());

        for (Map.Entry<Integer, List<ArchiveMessageCounts.TypeSlots>> entry : byPort.entrySet()) {
            int port = entry.getKey();
            Category category = ports.categoryOfPort().get(port);

            for (ArchiveMessageCounts.TypeSlots type : entry.getValue()) {
                String key = String.format("%s|%06d|%012d", file.server(), port, type.opcode());
                lines.computeIfAbsent(key, ignored -> new MessageTypeLine(file.server(), port, sensorOf(file.server(), port), category,
                        type.opcode(), type.name(), new long[bins.count()])).add(type.slots(), bins);
            }
        }
    }

    // ------------------------------------------------------------------ sensors

    /** A sensor's key: its server and port, "paz-opr03:5001". */
    private static String sensorOf(String server, int port) {
        return server + ":" + port;
    }

    private static String serverOf(String sensor) {
        return sensor.substring(0, sensor.lastIndexOf(':'));
    }

    private static int portOf(String sensor) {
        return Integer.parseInt(sensor.substring(sensor.lastIndexOf(':') + 1));
    }

    /** The capture has packets and some of them may fall in the graph's range. */
    private static boolean overlaps(CaptureSummary summary, TimeBins bins) {
        return summary.binUs() > 0 && summary.endUs() >= bins.fromUs() && summary.startUs() <= bins.toUs();
    }

    // ------------------------------------------------------------------ cut

    /**
     * Cuts the window: each chosen sensor joins its category (remembered), then every file of its server with data in
     * the window is stored once and gives a record per chosen port, "name · server [port]", cut to the window. A file
     * without messages of a port in the window gives no record for it. An event with that name holds them all.
     */
    public Event cut(CutRequest request) {
        if (request.name() == null || request.name().isBlank()) throw ApiException.unprocessable("NAME_REQUIRED", "Name is required");
        String name = request.name().trim();
        long from = requireRange(request.fromUs(), request.toUs());
        long to = request.toUs();

        if (request.sensors() == null || request.sensors().isEmpty()) {
            throw ApiException.badRequest("TIMELINE_NO_SENSORS", "Choose at least one sensor");
        }
        Map<String, String> mapping = new LinkedHashMap<>();
        Map<String, Map<Integer, String>> byServer = new LinkedHashMap<>();

        for (Sensor sensor : request.sensors()) {
            if (sensor.server() == null || sensor.server().isBlank() || sensor.categoryId() == null || sensor.categoryId().isBlank()) {
                throw ApiException.unprocessable("TIMELINE_SENSOR_CATEGORY", Map.of("sensor", sensor.server() + ":" + sensor.port()),
                        "Every sensor needs a category");
            }
            mapping.put(sensor.server() + ":" + sensor.port(), sensor.categoryId());
            byServer.computeIfAbsent(sensor.server(), key -> new LinkedHashMap<>()).put(sensor.port(), sensor.categoryId());
        }
        if (events.nameUsed(name)) throw ApiException.conflict("EVENT_NAME_TAKEN", Map.of("name", name), "Event name already used");
        taxonomy.mapSensors(mapping);
        List<String> created = new ArrayList<>();

        for (ServerFile file : files(List.copyOf(byServer.keySet()), from, to)) {
            CaptureSummary summary = file.summary();
            if (summary == null || summary.endUs() < from || summary.startUs() > to) continue;
            created.addAll(cutFile(file, byServer.get(file.server()), name, request, Math.max(from, summary.startUs()),
                    Math.min(to, summary.endUs())));
        }
        if (created.isEmpty()) throw ApiException.unprocessable("TIMELINE_NOTHING_IN_WINDOW", "The chosen sensors have nothing in this window");
        return events.create(new EventService.CreateRequest(name, request.description(), from, to, created, null, request.createdBy()));
    }

    /** Stores one archive file and makes a record per chosen port that has messages in the window. */
    private List<String> cutFile(ServerFile file, Map<Integer, String> ports, String name, CutRequest request, long startUs, long endUs) {
        Path work = settings.workDir().resolve("archive-cut").resolve(UUID.randomUUID() + ".pcap");
        List<String> created = new ArrayList<>();

        try {
            OpenedPcap opened = summaries.download(file.object(), work);
            if (!opened.isPcap()) return created;
            UploadService.Upload upload = uploads.registerScanned(opened.path(), opened.name(), opened.size(), opened.sha256(),
                    file.summary(), request.createdBy());
            String fileId = null;

            try {
                for (Map.Entry<Integer, String> port : ports.entrySet()) {
                    try {
                        Record record = records.create(new RecordService.CreateRequest(fileId == null ? upload.id() : null, fileId,
                                name + " · " + file.server() + " [" + port.getKey() + "]", request.description(), port.getValue(),
                                List.of(), List.of(port.getKey()), null, startUs, endUs, request.createdBy(), "NEW_NAME", null));
                        created.add(record.id());
                        if (fileId == null) fileId = record.fileId();
                    } catch (ApiException e) {
                        if (e.status() != 422) throw e; // no messages of that port in the window
                    }
                }
            } finally {
                uploads.discard(upload.id()); // the stored file stays; an unused download is deleted
            }
        } catch (IOException e) {
            throw ApiException.internal("ARCHIVE_READ_FAILED", ApiException.reason(e), "Cannot read archive file " + file.object().key());
        } finally {
            try {
                Files.deleteIfExists(work);
            } catch (IOException ignored) {
                // moved into storage, or a temp file
            }
        }
        return created;
    }

    // ------------------------------------------------------------------ archive files

    /** One archive file of a server, and its summary (null when it is not a readable pcap). */
    private record ServerFile(String server, ArchiveObject object, CaptureSummary summary) {
    }

    /** The server folders' names (without the slash), in name order. */
    List<String> servers() {
        requireSummaries();
        String prefix = settings.serverFolderPrefix() == null ? "" : settings.serverFolderPrefix();
        return archive.browse("").folders().stream()
                .map(folder -> folder.endsWith("/") ? folder.substring(0, folder.length() - 1) : folder)
                .filter(folder -> folder.startsWith(prefix)).sorted().toList();
    }

    /** The servers' files timed (by name, else LastModified) from the margin before the range to its end, read in parallel. */
    private List<ServerFile> files(List<String> servers, long from, long to) {
        requireSummaries();
        TimeSpan span = new TimeSpan(from - settings.marginUs(), to);
        FileNameTime names = archive.names(null);
        List<String> serverOf = new ArrayList<>();
        List<ArchiveObject> objects = new ArrayList<>();

        for (String server : servers) {
            for (ArchiveObject object : archive.selectFolder(server + "/", true, span, names)) {
                serverOf.add(server);
                objects.add(object);
            }
        }

        if (objects.size() > settings.maxFiles()) {
            throw ApiException.unprocessable("TIMELINE_TOO_MANY_FILES", Map.of("count", objects.size(), "max", settings.maxFiles()),
                    "Too many archive files in this range");
        }
        List<Future<CaptureSummary>> reads = objects.stream().map(object -> readers.submit(() -> summaries.summary(object))).toList();
        List<ServerFile> files = new ArrayList<>();

        for (int i = 0; i < objects.size(); i++) {
            try {
                files.add(new ServerFile(serverOf.get(i), objects.get(i), reads.get(i).get()));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw ApiException.internal("ARCHIVE_READ_FAILED", Map.of("reason", "interrupted"), "Reading the archive was interrupted");
            } catch (ExecutionException e) {
                files.add(new ServerFile(serverOf.get(i), objects.get(i), null));
            }
        }
        return files;
    }

    /** The port the sensor plays: the category's side when it has one, else the destination (server) side. */
    private static boolean sensorSide(CaptureSummary.Endpoint endpoint, Category category) {
        if (category == null) return endpoint.role().equals("dst");
        EConnectionMode mode = category.mode();
        return endpoint.protocol().equals(mode.tcp() ? "TCP" : "UDP") && endpoint.role().equals(mode.filterOnDestination() ? "dst" : "src");
    }

    private void requireSummaries() {
        if (summaries == null) throw ApiException.unprocessable("ARCHIVE_NOT_CONFIGURED", "No archive S3 is configured");
    }

    private static long requireRange(Long fromUs, Long toUs) {
        if (fromUs == null || toUs == null || fromUs >= toUs) throw ApiException.badRequest("INVALID_RANGE", "The range needs a start before its end");
        return fromUs;
    }
}
