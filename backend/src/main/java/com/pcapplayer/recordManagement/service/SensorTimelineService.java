package com.pcapplayer.recordManagement.service;

import com.pcapplayer.common.Strings;
import com.pcapplayer.errorHandling.ApiException;
import com.pcapplayer.icd.analysis.MessageTypeBinsAnalyzer;
import com.pcapplayer.icd.decode.ScriptDecoder;
import com.pcapplayer.icd.model.IcdDefinition;
import com.pcapplayer.pcapProcessing.script.EConnectionMode;
import com.pcapplayer.pcapProcessing.script.ReplayScript;
import com.pcapplayer.pcapProcessing.summary.CaptureSummary;
import com.pcapplayer.recordManagement.model.Category;
import com.pcapplayer.recordManagement.model.Event;
import com.pcapplayer.recordManagement.model.PcapFile;
import com.pcapplayer.recordManagement.model.Record;
import com.pcapplayer.recordManagement.repository.CatalogRepository;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import static com.pcapplayer.recordManagement.service.CatalogSupport.nameExists;
import static com.pcapplayer.recordManagement.service.CatalogSupport.nameTaken;
import static com.pcapplayer.recordManagement.service.CatalogSupport.requireName;

/**
 * The sensors timeline: for a time range, the packets of every sensor (a category's port) in all the recordings of the
 * catalog, from the captures' stored summaries (no decoding). A window of it can then be cut: each chosen sensor's
 * recordings in the window become new records on the same stored files, grouped in a new event.
 */
public class SensorTimelineService {

    static final int DEFAULT_BINS = 300;
    static final int MAX_BINS = 2000;

    /** One sensor: a category's port, and its packets per bin (each capture bucket counted once). */
    public record Line(String categoryId, String categoryName, int port, long packets, long[] counts) {
    }

    /** @param records the records that overlap the range */
    public record Timeline(long fromUs, long toUs, long binUs, List<Line> lines, int records) {
    }

    /**
     * @param bins  null = {@value #DEFAULT_BINS}
     * @param icdId only the recordings whose ICD (their own, else their category's) is this one; null = all
     */
    public record TimelineRequest(Long fromUs, Long toUs, Integer bins, String icdId) {

        public TimelineRequest(Long fromUs, Long toUs, Integer bins) {
            this(fromUs, toUs, bins, null);
        }
    }

    /** One message type of one sensor, decoded with {@code icdId}, and its messages per bin. */
    public record MessageLine(String categoryId, String categoryName, int port, String icdId, long opcode, String name,
                              long messages, long[] counts) {
    }

    /**
     * Decoded messages per sensor and message type.
     *
     * @param decoded    stretches of recordings decoded (records joined per file where they touch)
     * @param withoutIcd recordings in the range with no ICD, so not decoded
     */
    public record MessageTimeline(long fromUs, long toUs, long binUs, List<MessageLine> lines, int decoded, int withoutIcd) {
    }

    /** A sensor to cut. */
    public record Sensor(String categoryId, int port) {
    }

    /** @param sensors the sensors to cut; their recordings in the window become records of the new event */
    public record CutRequest(String name, String description, Long fromUs, Long toUs, List<Sensor> sensors, String createdBy) {
    }

    private final CatalogRepository repo;
    private final RecordService records;
    private final EventService events;
    private final RecordDecodeService decoding;
    private final IcdService icds;
    private final int maxDecoded;

    /** @param maxDecoded the message-types timeline decodes at most this many stretches of recordings */
    SensorTimelineService(CatalogSupport catalog, RecordService records, EventService events, RecordDecodeService decoding,
                          IcdService icds, int maxDecoded) {
        this.repo = catalog.repo;
        this.records = records;
        this.events = events;
        this.decoding = decoding;
        this.icds = icds;
        this.maxDecoded = maxDecoded;
    }

    public Timeline timeline(TimelineRequest request) {
        return timeline(request.fromUs(), request.toUs(), request.bins(), request.icdId());
    }

    /** @param bins null = {@value #DEFAULT_BINS} */
    public Timeline timeline(Long fromUs, Long toUs, Integer bins) {
        return timeline(fromUs, toUs, bins, null);
    }

    private Timeline timeline(Long fromUs, Long toUs, Integer bins, String icdId) {
        long from = requireRange(fromUs, toUs);
        long to = toUs;
        int binCount = binCount(bins);
        long binUs = Math.max(1, (to - from + binCount) / binCount);
        Map<Sensor, long[]> counts = new LinkedHashMap<>();
        Map<Sensor, Set<String>> seen = new LinkedHashMap<>();
        int overlapping = 0;

        for (Record record : repo.records()) {
            if (record.endUs() < from || record.startUs() > to) continue;
            Category category = repo.category(record.categoryId());
            PcapFile file = repo.file(record.fileId());
            if (category == null || file == null || !icdMatches(record, category, icdId)) continue;
            overlapping++;
            CaptureSummary summary = file.summary();
            if (summary.binUs() <= 0) continue;

            for (int port : record.ports()) {
                CaptureSummary.Endpoint endpoint = endpoint(summary, category.mode(), port);
                if (endpoint == null || endpoint.counts() == null) continue;
                Sensor sensor = new Sensor(category.id(), port);
                long[] line = counts.computeIfAbsent(sensor, key -> new long[binCount]);
                Set<String> buckets = seen.computeIfAbsent(sensor, key -> new HashSet<>());

                for (int i = 0; i < endpoint.counts().length; i++) {
                    if (endpoint.counts()[i] == 0) continue;
                    int bucket = endpoint.binFrom() + i;
                    long timeUs = summary.startUs() + bucket * summary.binUs();
                    if (timeUs < Math.max(from, record.startUs()) || timeUs > Math.min(to, record.endUs())) continue;
                    // two records of one category on the same file and port count its packets once
                    if (!buckets.add(file.id() + ":" + bucket)) continue;
                    line[(int) Math.min(binCount - 1, (timeUs - from) / binUs)] += endpoint.counts()[i];
                }
            }
        }
        List<Line> lines = new ArrayList<>();

        for (Map.Entry<Sensor, long[]> entry : counts.entrySet()) {
            Category category = repo.category(entry.getKey().categoryId());
            long packets = 0;
            for (long count : entry.getValue()) packets += count;
            lines.add(new Line(category.id(), category.name(), entry.getKey().port(), packets, entry.getValue()));
        }
        lines.sort(Comparator.comparing(Line::categoryName, String.CASE_INSENSITIVE_ORDER).thenComparingInt(Line::port));
        return new Timeline(from, to, binUs, lines, overlapping);
    }

    /**
     * The message types each sensor's recordings hold over the range, decoded with their ICD (the record's own, else
     * its category's): a line per sensor and type. Records of one sensor are joined per file where they touch, so
     * nothing is counted twice; recordings without an ICD are left out (and counted).
     */
    public MessageTimeline messages(TimelineRequest request) {
        long from = requireRange(request.fromUs(), request.toUs());
        long to = request.toUs();
        int binCount = binCount(request.bins());
        long binUs = Math.max(1, (to - from + binCount) / binCount);
        String icdFilter = Strings.isBlank(request.icdId()) ? null : request.icdId();
        DecodableSensors found = decodableSensors(from, to, icdFilter);
        Map<Sensor, List<Piece>> pieces = piecesToDecode(found.sensors(), from, to, icdFilter);
        List<MessageLine> lines = new ArrayList<>();

        for (Map.Entry<Sensor, List<Piece>> entry : pieces.entrySet()) {
            lines.addAll(decodeSensor(entry.getKey(), entry.getValue(), new MessageBins(from, binUs, binCount)));
        }
        lines.sort(Comparator.comparing(MessageLine::categoryName, String.CASE_INSENSITIVE_ORDER).thenComparingInt(MessageLine::port)
                .thenComparingLong(MessageLine::opcode));
        int decoded = pieces.values().stream().mapToInt(List::size).sum();
        return new MessageTimeline(from, to, binUs, lines, decoded, found.withoutIcd());
    }

    /** The sensors whose recordings in the range can be decoded, and how many recordings have no ICD. */
    private record DecodableSensors(Set<Sensor> sensors, int withoutIcd) {
    }

    /** The graph's bins for decoded messages: from epoch µs, {@code count} bins of {@code binUs}. */
    private record MessageBins(long fromUs, long binUs, int count) {
    }

    /**
     * The sensors (category and port) of the recordings in the range that have an ICD (the one asked for, when
     * filtered). Recordings without an ICD are counted, unless filtering by ICD, where they simply do not match.
     */
    private DecodableSensors decodableSensors(long from, long to, String icdFilter) {
        Set<Sensor> sensors = new LinkedHashSet<>();
        int withoutIcd = 0;

        for (Record record : repo.records()) {
            Category category = repo.category(record.categoryId());
            if (category == null || record.endUs() < from || record.startUs() > to) continue;

            if (record.effectiveIcdId(category) == null) {
                if (icdFilter == null) withoutIcd++;
                continue;
            }
            if (icdMatches(record, category, icdFilter)) record.ports().forEach(port -> sensors.add(new Sensor(category.id(), port)));
        }
        return new DecodableSensors(sensors, withoutIcd);
    }

    /** Each sensor's stretches of recordings to decode; more than the limit in all is refused before any decoding. */
    private Map<Sensor, List<Piece>> piecesToDecode(Set<Sensor> sensors, long from, long to, String icdFilter) {
        Map<Sensor, List<Piece>> pieces = new LinkedHashMap<>();

        Predicate<Record> decodable = record -> {
            Category category = repo.category(record.categoryId());
            return record.effectiveIcdId(category) != null && icdMatches(record, category, icdFilter);
        };

        for (Sensor sensor : sensors) {
            pieces.put(sensor, pieces(sensor, from, to, decodable));
        }
        int total = pieces.values().stream().mapToInt(List::size).sum();

        if (total > maxDecoded) {
            throw ApiException.unprocessable("TIMELINE_TOO_MANY_RECORDS", Map.of("count", total, "max", maxDecoded),
                    "Too many recordings to decode in this range");
        }
        return pieces;
    }

    /** Decodes one sensor's stretches with their ICD: a line per message type (and ICD, when its records differ). */
    private List<MessageLine> decodeSensor(Sensor sensor, List<Piece> pieces, MessageBins bins) {
        Category category = repo.category(sensor.categoryId());
        Map<String, MessageTypeBinsAnalyzer> byIcd = new LinkedHashMap<>();

        for (Piece piece : pieces) {
            IcdDefinition icd = icds.find(piece.source().effectiveIcdId(category));
            if (icd == null) continue;
            MessageTypeBinsAnalyzer analyzer = byIcd.computeIfAbsent(icd.id(),
                    key -> new MessageTypeBinsAnalyzer(category.mode(), sensor.port(), bins.fromUs(), bins.binUs(), bins.count()));
            ReplayScript script = decoding.scriptOf(piece.source(), category, piece.startUs(), piece.endUs());
            ScriptDecoder.decode(script, TimeUnit.MICROSECONDS.toNanos(piece.startUs()), icd, analyzer);
        }
        List<MessageLine> lines = new ArrayList<>();
        byIcd.forEach((icdId, analyzer) -> analyzer.types().forEach(type -> lines.add(new MessageLine(category.id(), category.name(),
                sensor.port(), icdId, type.opcode(), type.name(), type.total(), type.counts()))));
        return lines;
    }

    /** No filter, or the record's ICD (its own, else its category's) is the one asked for. */
    private static boolean icdMatches(Record record, Category category, String icdId) {
        return Strings.isBlank(icdId) || icdId.equals(record.effectiveIcdId(category));
    }

    private static int binCount(Integer bins) {
        int binCount = bins == null ? DEFAULT_BINS : bins;

        if (binCount < 1 || binCount > MAX_BINS) {
            throw ApiException.badRequest("INVALID_BINS", "Bins must be between 1 and " + MAX_BINS);
        }
        return binCount;
    }

    /**
     * Cuts the window: for each chosen sensor, its recordings in the window (records of the category with that port,
     * joined per file) become new records "name · category [port]" with only that port, on the same stored files;
     * then an event with that name holds them. A part with no messages of the port is left out.
     */
    public Event cut(CutRequest request) {
        String name = requireName(request.name());
        long from = requireRange(request.fromUs(), request.toUs());
        long to = request.toUs();

        if (request.sensors() == null || request.sensors().isEmpty()) {
            throw ApiException.badRequest("TIMELINE_NO_SENSORS", "Choose at least one sensor");
        }
        if (nameTaken(repo.events(), Event::name, Event::id, name, null)) throw nameExists("EVENT_NAME_TAKEN", name, "Event name already used");
        List<String> created = new ArrayList<>();

        for (Sensor sensor : new LinkedHashSet<>(request.sensors())) {
            Category category = repo.category(sensor.categoryId());
            if (category == null) throw ApiException.notFound("Category");

            for (Piece piece : pieces(sensor, from, to, record -> true)) {
                try {
                    created.add(records.create(new RecordService.CreateRequest(null, piece.source().fileId(),
                            name + " · " + category.name() + " [" + sensor.port() + "]", request.description(), category.id(),
                            piece.source().tagIds(), List.of(sensor.port()), piece.source().ip(), piece.startUs(), piece.endUs(),
                            request.createdBy(), "NEW_NAME", piece.source().icdId())).id());
                } catch (ApiException e) {
                    if (e.status() != 422) throw e; // no messages of that port in the piece: nothing to play
                }
            }
        }
        if (created.isEmpty()) throw ApiException.unprocessable("TIMELINE_NOTHING_IN_WINDOW", "The chosen sensors have nothing in this window");
        return events.create(new EventService.CreateRequest(name, request.description(), from, to, created, null, request.createdBy()));
    }

    /** A stretch of one file to cut, inside the window; {@code source} gives its tags, IP filter and ICD. */
    private record Piece(Record source, long startUs, long endUs) {
    }

    /** The sensor's records in the window that {@code include} keeps, joined per file where their ranges touch or overlap. */
    private List<Piece> pieces(Sensor sensor, long from, long to, Predicate<Record> include) {
        List<Record> matching = repo.records().stream()
                .filter(record -> record.categoryId().equals(sensor.categoryId()) && record.ports().contains(sensor.port()))
                .filter(record -> record.endUs() >= from && record.startUs() <= to)
                .filter(include)
                .sorted(Comparator.comparing(Record::fileId).thenComparingLong(Record::startUs)).toList();
        List<Piece> pieces = new ArrayList<>();

        for (Record record : matching) {
            long start = Math.max(from, record.startUs());
            long end = Math.min(to, record.endUs());
            Piece last = pieces.isEmpty() ? null : pieces.get(pieces.size() - 1);

            if (last != null && last.source().fileId().equals(record.fileId()) && start <= last.endUs()) {
                pieces.set(pieces.size() - 1, new Piece(last.source(), last.startUs(), Math.max(last.endUs(), end)));
            } else {
                pieces.add(new Piece(record, start, end));
            }
        }
        return pieces;
    }

    /** The capture's endpoint the mode plays for this port (the server side, or the client side in TCP client mode). */
    public static CaptureSummary.Endpoint endpoint(CaptureSummary summary, EConnectionMode mode, int port) {
        String protocol = mode.tcp() ? "TCP" : "UDP";
        String role = mode.filterOnDestination() ? "dst" : "src";
        return summary.endpoints().stream()
                .filter(endpoint -> endpoint.port() == port && endpoint.protocol().equals(protocol) && endpoint.role().equals(role))
                .findFirst().orElse(null);
    }

    private static long requireRange(Long fromUs, Long toUs) {
        if (fromUs == null || toUs == null || fromUs >= toUs) {
            throw ApiException.badRequest("INVALID_RANGE", "The range needs a start before its end");
        }
        return fromUs;
    }
}
