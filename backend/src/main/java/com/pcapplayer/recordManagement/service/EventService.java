package com.pcapplayer.recordManagement.service;

import com.pcapplayer.common.Strings;
import com.pcapplayer.errorHandling.ApiException;
import com.pcapplayer.icd.analysis.IcdDetector;
import com.pcapplayer.icd.analysis.RelevanceAnalyzer;
import com.pcapplayer.icd.decode.ScriptDecoder;
import com.pcapplayer.icd.model.IcdDefinition;
import com.pcapplayer.pcapProcessing.script.ReplayScript;
import com.pcapplayer.recordManagement.model.Category;
import com.pcapplayer.recordManagement.model.Event;
import com.pcapplayer.recordManagement.model.EventTarget;
import com.pcapplayer.recordManagement.model.Record;
import com.pcapplayer.recordManagement.repository.CatalogRepository;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

import static com.pcapplayer.recordManagement.service.CatalogSupport.nameExists;
import static com.pcapplayer.recordManagement.service.CatalogSupport.nameTaken;
import static com.pcapplayer.recordManagement.service.CatalogSupport.requireName;
import static com.pcapplayer.recordManagement.service.CatalogSupport.writeToStorage;

/**
 * Events: records of several sources from the same time, kept together.
 * <ul>
 *   <li>{@link #search}: the catalog records that overlap a time range, each decoded in the overlap with its
 *       ICD and judged relevant when it has any message there that is not one of the ICD's keep-alive types.
 *       A record with no ICD is decoded with every ICD first ({@link IcdDetector}) and the best is proposed.</li>
 *   <li>{@link #create}, {@link #update}, {@link #delete}: the saved events. Saving can also give records the
 *       ICDs that were proposed for them.</li>
 * </ul>
 */
public class EventService {

    private static final Logger LOG = Logger.getLogger(EventService.class.getName());

    public record SearchRequest(Long fromUs, Long toUs) {
    }

    /**
     * One record that overlaps the range.
     *
     * @param icdId           the ICD it was judged with (null for NO_ICD)
     * @param icdDetected     true when {@code icdId} was detected, not the record's or its category's
     * @param detectedScore   share of the bytes the detected ICD decoded (0 when not detected)
     * @param overlapStartUs  where the record and the range overlap, epoch µs
     * @param firstRelevantUs first relevant message, epoch µs (null when none)
     */
    public record SearchRow(String recordId, String recordName, String categoryId, String icdId, boolean icdDetected,
                            double detectedScore, ERelevance relevance, long relevantCount, long keepAliveCount,
                            Long firstRelevantUs, Long lastRelevantUs, long overlapStartUs, long overlapEndUs,
                            List<RelevanceAnalyzer.TypeCount> counts) {
    }

    /** @param truncated true when more records overlapped than {@code maxRecords}; only the first ones were checked */
    public record SearchResult(long fromUs, long toUs, List<SearchRow> rows, boolean truncated, int maxRecords) {
    }

    /** @param assignIcds record id → ICD id to save as the record's own ICD (the detected ones the user kept) */
    public record CreateRequest(String name, String description, Long fromUs, Long toUs, List<String> recordIds,
                                Map<String, String> assignIcds, String createdBy) {
    }

    /** Any field may be null to keep it. */
    public record UpdateRequest(String name, String description, List<String> recordIds) {
    }

    private final CatalogSupport catalog;
    private final CatalogRepository repo;
    private final RecordDecodeService decoding;
    private final IcdService icds;
    private final int maxRecords;

    EventService(CatalogSupport catalog, RecordDecodeService decoding, IcdService icds, int maxRecords) {
        this.catalog = catalog;
        this.repo = catalog.repo;
        this.decoding = decoding;
        this.icds = icds;
        this.maxRecords = maxRecords;
    }

    // ------------------------------------------------------------------ search

    /** The catalog records overlapping the range, relevant ones first, then by name. */
    public SearchResult search(SearchRequest request) {
        long fromUs = requireTime(request.fromUs(), "fromUs");
        long toUs = requireTime(request.toUs(), "toUs");
        if (fromUs > toUs) throw ApiException.unprocessable("INVALID_TIME_RANGE", "The start is after the end");

        List<Record> overlapping = repo.records().stream()
                .filter(record -> record.startUs() <= toUs && record.endUs() >= fromUs)
                .sorted(Comparator.comparingLong(Record::startUs))
                .toList();
        List<IcdDefinition> allIcds = icds.definitions();
        List<SearchRow> rows = new ArrayList<>();

        for (Record record : overlapping.subList(0, Math.min(overlapping.size(), maxRecords))) {
            Category category = repo.category(record.categoryId());
            if (category != null) rows.add(judge(record, category, fromUs, toUs, allIcds));
        }
        rows.sort(Comparator.comparing(SearchRow::relevance).thenComparing(SearchRow::recordName, String.CASE_INSENSITIVE_ORDER));
        return new SearchResult(fromUs, toUs, rows, overlapping.size() > maxRecords, maxRecords);
    }

    private SearchRow judge(Record record, Category category, long fromUs, long toUs, List<IcdDefinition> allIcds) {
        long startUs = Math.max(fromUs, record.startUs());
        long endUs = Math.min(toUs, record.endUs());
        long startNanos = TimeUnit.MICROSECONDS.toNanos(startUs);
        ReplayScript script;

        try {
            script = decoding.scriptOf(record, category, startUs, endUs);
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "Event search: cannot read record " + record.name(), e);
            return row(record, null, false, 0, ERelevance.NO_DATA_IN_RANGE, null, startUs, endUs);
        }
        String icdId = record.effectiveIcdId(category);
        IcdDefinition icd = icdId == null ? null : icds.find(icdId);
        boolean detected = false;
        double score = 0;

        if (icd == null) {
            IcdDetector.Detection detection = IcdDetector.detect(script, startNanos, allIcds);
            if (detection.best() == null) return row(record, null, false, 0, ERelevance.NO_ICD, null, startUs, endUs);
            icd = icds.find(detection.best().icdId());
            detected = true;
            score = detection.best().score();
        }
        RelevanceAnalyzer relevance = new RelevanceAnalyzer(new HashSet<>(icds.settingsOrEmpty(icd.id()).keepAliveOpcodes()));
        ScriptDecoder.decode(script, startNanos, icd, relevance);
        ERelevance verdict = relevance.relevant() ? ERelevance.RELEVANT
                : relevance.keepAliveCount() > 0 ? ERelevance.ONLY_KEEPALIVE : ERelevance.NO_DATA_IN_RANGE;
        return row(record, icd.id(), detected, score, verdict, relevance, startUs, endUs);
    }

    private static SearchRow row(Record record, String icdId, boolean detected, double score, ERelevance relevance,
                                 RelevanceAnalyzer analyzer, long startUs, long endUs) {
        boolean anyRelevant = analyzer != null && analyzer.relevant();
        return new SearchRow(record.id(), record.name(), record.categoryId(), icdId, detected, score, relevance,
                analyzer == null ? 0 : analyzer.relevantCount(), analyzer == null ? 0 : analyzer.keepAliveCount(),
                anyRelevant ? TimeUnit.NANOSECONDS.toMicros(analyzer.firstRelevantNanos()) : null,
                anyRelevant ? TimeUnit.NANOSECONDS.toMicros(analyzer.lastRelevantNanos()) : null,
                startUs, endUs, analyzer == null ? List.of() : analyzer.counts());
    }

    // ------------------------------------------------------------------ saved events

    /** True when an event already has this name (ignoring case). */
    public boolean nameUsed(String name) {
        return CatalogSupport.nameTaken(repo.events(), Event::name, Event::id, name == null ? "" : name.trim(), null);
    }

    public Event create(CreateRequest request) {
        String name = requireName(request.name());
        long fromUs = requireTime(request.fromUs(), "fromUs");
        long toUs = requireTime(request.toUs(), "toUs");
        if (fromUs > toUs) throw ApiException.unprocessable("INVALID_TIME_RANGE", "The start is after the end");
        Map<String, String> assign = request.assignIcds() == null ? Map.of() : new LinkedHashMap<>(request.assignIcds());
        assign.values().forEach(icds::require);

        return catalog.mutate(() -> {
            if (nameTaken(repo.events(), Event::name, Event::id, name, null)) throw nameExists("EVENT_NAME_TAKEN", name, "Event name already used");
            List<String> recordIds = existingRecords(request.recordIds());
            long now = System.currentTimeMillis();
            Event event = new Event(UUID.randomUUID().toString(), name, Strings.trimToEmpty(request.description()), fromUs, toUs,
                    recordIds, request.createdBy(), now, now, Map.of());
            assign.keySet().retainAll(recordIds);
            icds.applyIcds(assign);
            writeToStorage(() -> repo.putEvent(event));
            return event;
        });
    }

    public Event update(String id, UpdateRequest request) {
        String newName = request.name() == null ? null : requireName(request.name());

        return catalog.mutate(() -> {
            Event old = requireEvent(id);
            String name = newName == null ? old.name() : newName;
            if (nameTaken(repo.events(), Event::name, Event::id, name, id)) throw nameExists("EVENT_NAME_TAKEN", name, "Event name already used");
            List<String> recordIds = request.recordIds() == null ? old.recordIds() : existingRecords(request.recordIds());
            String description = request.description() == null ? old.description() : request.description().trim();
            Map<String, EventTarget> targets = new LinkedHashMap<>(old.targets());
            targets.keySet().retainAll(recordIds); // a removed record forgets its target
            Event event = new Event(id, name, description, old.fromUs(), old.toUs(), recordIds, old.createdBy(), old.createdAtMs(),
                    System.currentTimeMillis(), targets);
            writeToStorage(() -> repo.putEvent(event));
            return event;
        });
    }

    /**
     * Remembers where the event's records were played ("Play event"), so the next time starts with the same targets.
     * Targets of records that are not in the event are ignored; records not mentioned keep theirs.
     */
    public Event saveTargets(String id, Map<String, EventTarget> played) {
        return catalog.mutate(() -> {
            Event old = requireEvent(id);
            Map<String, EventTarget> targets = new LinkedHashMap<>(old.targets());

            if (played != null) {
                played.forEach((recordId, target) -> {
                    if (target != null && old.recordIds().contains(recordId) && target.port() >= 1 && target.port() <= 65535) {
                        targets.put(recordId, new EventTarget(Strings.blankToNull(target.host()), target.port()));
                    }
                });
            }
            Event event = new Event(id, old.name(), old.description(), old.fromUs(), old.toUs(), old.recordIds(), old.createdBy(),
                    old.createdAtMs(), System.currentTimeMillis(), targets);
            writeToStorage(() -> repo.putEvent(event));
            return event;
        });
    }

    /** Deletes the event only; its records stay. */
    public void delete(String id) {
        catalog.mutate(() -> {
            requireEvent(id);
            writeToStorage(() -> repo.deleteEvent(id));
        });
    }

    private Event requireEvent(String id) {
        Event event = id == null ? null : repo.event(id);
        if (event == null) throw ApiException.notFound("EVENT_NOT_FOUND", Map.of("id", String.valueOf(id)), "Event not found");
        return event;
    }

    /** The ids that are records, without duplicates; at least one. */
    private List<String> existingRecords(List<String> recordIds) {
        List<String> existing = recordIds == null ? List.of()
                : new LinkedHashSet<>(recordIds).stream().filter(id -> id != null && repo.record(id) != null).toList();
        if (existing.isEmpty()) throw ApiException.unprocessable("RECORDS_REQUIRED", "Choose at least one record");
        return existing;
    }

    private static long requireTime(Long value, String name) {
        if (value == null) throw ApiException.unprocessable("TIME_REQUIRED", Map.of("field", name), "Give the start and the end");
        return value;
    }
}
