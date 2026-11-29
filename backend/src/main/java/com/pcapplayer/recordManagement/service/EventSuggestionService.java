package com.pcapplayer.recordManagement.service;

import com.pcapplayer.errorHandling.ApiException;
import com.pcapplayer.icd.analysis.RelevanceAnalyzer;
import com.pcapplayer.icd.decode.ScriptDecoder;
import com.pcapplayer.icd.model.IcdDefinition;
import com.pcapplayer.pcapProcessing.script.ReplayScript;
import com.pcapplayer.recordManagement.model.Category;
import com.pcapplayer.recordManagement.model.Event;
import com.pcapplayer.recordManagement.model.Record;
import com.pcapplayer.recordManagement.model.RelevanceStats;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;

import static com.pcapplayer.recordManagement.service.CatalogSupport.writeToStorage;

/**
 * Suggests events: moments when several records (default 2) have relevant data at the same time.
 * <p>
 * Each record with an ICD (its own or its category's) is split into its relevant parts ({@link RelevanceAnalyzer},
 * the ICD's keep-alive types); the parts are stored with the record ({@link RelevanceStats}) and found again only
 * when the ICD, its keep-alive types, the record's range or the split settings changed. {@link EventWindows} then
 * finds where at least {@code minRecords} records overlap. A moment already saved as an event (an event overlapping
 * it that holds all its records) is left out.
 */
public class EventSuggestionService {

    private static final Logger LOG = Logger.getLogger(EventSuggestionService.class.getName());
    private static final int THREADS = 4;
    static final int DEFAULT_MIN_RECORDS = 2;
    static final int MAX_SUGGESTIONS = 200;

    /**
     * @param minRecords    records with relevant data together (default 2, at least 2)
     * @param gapSeconds    relevant messages closer than this belong to one part (default 30)
     * @param marginSeconds added on both sides of each part (default 5)
     * @param fromUs        only records overlapping this range (null = all)
     */
    public record SuggestRequest(Integer minRecords, Double gapSeconds, Double marginSeconds, Long fromUs, Long toUs) {
    }

    /** @param relevantCount the record's relevant messages in the window */
    public record SuggestedRecord(String recordId, String recordName, String categoryId, int relevantCount) {
    }

    /** A moment, epoch µs, and the records with relevant data in it. */
    public record Suggestion(long fromUs, long toUs, List<SuggestedRecord> records) {
    }

    /**
     * @param recordsChecked records split into parts
     * @param withoutIcd     records left out: no ICD of their own or from their category
     * @param unreadable     records left out: their file could not be read
     * @param truncated      more than {@value #MAX_SUGGESTIONS} suggestions; the newest are listed
     */
    public record Suggestions(List<Suggestion> suggestions, int recordsChecked, int withoutIcd, int unreadable, boolean truncated) {
    }

    /** A record to split, with what it is split by. */
    private record Pending(Record record, Category category, IcdDefinition icd, List<Long> keepAlive) {
    }

    private final CatalogSupport catalog;
    private final RecordDecodeService decoding;
    private final IcdService icds;

    EventSuggestionService(CatalogSupport catalog, RecordDecodeService decoding, IcdService icds) {
        this.catalog = catalog;
        this.decoding = decoding;
        this.icds = icds;
    }

    public Suggestions suggest(SuggestRequest request) {
        int minRecords = request.minRecords() == null ? DEFAULT_MIN_RECORDS : request.minRecords();
        if (minRecords < 2) throw ApiException.unprocessable("INVALID_MIN_RECORDS", Map.of(), "An event needs at least 2 records");

        if (request.fromUs() != null && request.toUs() != null && request.fromUs() > request.toUs()) {
            throw ApiException.unprocessable("INVALID_TIME_RANGE", "The start is after the end");
        }
        long gapNanos = nanos(request.gapSeconds(), RelevantPartsService.DEFAULT_GAP_SECONDS);
        long marginNanos = nanos(request.marginSeconds(), RelevantPartsService.DEFAULT_MARGIN_SECONDS);
        Map<String, RelevanceStats> found = new ConcurrentHashMap<>();
        List<Pending> pending = new ArrayList<>();
        int withoutIcd = 0;

        for (Record record : catalog.repo.records()) {
            if (request.fromUs() != null && record.endUs() < request.fromUs()) continue;
            if (request.toUs() != null && record.startUs() > request.toUs()) continue;
            Category category = catalog.repo.category(record.categoryId());
            String icdId = record.effectiveIcdId(category);
            IcdDefinition icd = icdId == null ? null : icds.find(icdId);

            if (icd == null) {
                withoutIcd++;
                continue;
            }
            List<Long> keepAlive = icds.settingsOrEmpty(icdId).keepAliveOpcodes().stream().distinct().sorted().toList();
            RelevanceStats stored = record.relevance();

            if (stored != null && stored.matches(icdId, keepAlive, record.startUs(), record.endUs(), gapNanos, marginNanos)) {
                found.put(record.id(), stored);
            } else {
                pending.add(new Pending(record, category, icd, keepAlive));
            }
        }
        AtomicInteger unreadable = new AtomicInteger();

        if (!pending.isEmpty()) {
            Map<String, RelevanceStats> split = splitAll(pending, gapNanos, marginNanos, unreadable);
            found.putAll(split);
            store(split);
        }
        return suggestionsFrom(found, minRecords, withoutIcd, unreadable.get());
    }

    private Suggestions suggestionsFrom(Map<String, RelevanceStats> found, int minRecords, int withoutIcd, int unreadable) {
        List<EventWindows.Part> parts = new ArrayList<>();
        found.forEach((id, stats) -> stats.parts().forEach(span -> parts.add(new EventWindows.Part(id, span.startUs(), span.endUs()))));
        List<Event> events = catalog.repo.events();
        List<Suggestion> suggestions = new ArrayList<>();

        for (EventWindows.Window window : EventWindows.find(parts, minRecords)) {
            if (alreadySaved(window, events)) continue;
            List<SuggestedRecord> members = new ArrayList<>();

            for (String id : window.recordIds()) {
                Record record = catalog.repo.record(id);
                if (record == null) continue;
                int relevant = found.get(id).parts().stream()
                        .filter(span -> span.startUs() <= window.toUs() && span.endUs() >= window.fromUs())
                        .mapToInt(RelevanceStats.Span::relevantCount).sum();
                members.add(new SuggestedRecord(id, record.name(), record.categoryId(), relevant));
            }
            members.sort(Comparator.comparing(SuggestedRecord::recordName, String.CASE_INSENSITIVE_ORDER));
            if (members.size() >= minRecords) suggestions.add(new Suggestion(window.fromUs(), window.toUs(), members));
        }
        suggestions.sort(Comparator.comparingLong(Suggestion::fromUs).reversed());
        boolean truncated = suggestions.size() > MAX_SUGGESTIONS;
        List<Suggestion> listed = truncated ? suggestions.subList(0, MAX_SUGGESTIONS) : suggestions;
        return new Suggestions(List.copyOf(listed), found.size(), withoutIcd, unreadable, truncated);
    }

    /** True when an event overlapping the window already holds all of its records. */
    static boolean alreadySaved(EventWindows.Window window, List<Event> events) {
        return events.stream().anyMatch(event -> event.fromUs() <= window.toUs() && event.toUs() >= window.fromUs()
                && new HashSet<>(event.recordIds()).containsAll(window.recordIds()));
    }

    /** Saves the new parts on their records (unless a record's range changed meanwhile), in one catalog write. */
    private void store(Map<String, RelevanceStats> split) {
        catalog.mutate(() -> {
            for (Map.Entry<String, RelevanceStats> entry : split.entrySet()) {
                Record current = catalog.repo.record(entry.getKey());
                RelevanceStats stats = entry.getValue();
                if (current == null || current.startUs() != stats.startUs() || current.endUs() != stats.endUs()) continue;
                writeToStorage(() -> catalog.repo.putRecord(current.withRelevance(stats)));
            }
        });
    }

    private Map<String, RelevanceStats> splitAll(List<Pending> pending, long gapNanos, long marginNanos, AtomicInteger unreadable) {
        Map<String, RelevanceStats> split = new ConcurrentHashMap<>();
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(THREADS, pending.size()));

        try {
            List<Future<?>> futures = new ArrayList<>();
            for (Pending item : pending) futures.add(pool.submit(() -> split.put(item.record().id(), splitOne(item, gapNanos, marginNanos))));

            for (Future<?> future : futures) {
                try {
                    future.get();
                } catch (ExecutionException e) {
                    unreadable.incrementAndGet();
                    LOG.log(Level.WARNING, "Event suggestions: cannot split a record", e.getCause());
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            pool.shutdownNow();
        }
        return split;
    }

    private RelevanceStats splitOne(Pending item, long gapNanos, long marginNanos) {
        Record record = item.record();
        ReplayScript script = decoding.scriptOf(record, item.category(), record.startUs(), record.endUs());
        long startNanos = TimeUnit.MICROSECONDS.toNanos(record.startUs());
        RelevanceAnalyzer relevance = new RelevanceAnalyzer(new HashSet<>(item.keepAlive()));
        ScriptDecoder.decode(script, startNanos, item.icd(), relevance);
        List<RelevanceStats.Span> spans = relevance.parts(gapNanos, marginNanos, 0, startNanos, TimeUnit.MICROSECONDS.toNanos(record.endUs())).stream()
                .map(part -> new RelevanceStats.Span(TimeUnit.NANOSECONDS.toMicros(part.startNanos()),
                        TimeUnit.NANOSECONDS.toMicros(part.endNanos()), part.relevantCount()))
                .toList();
        return new RelevanceStats(item.icd().id(), item.keepAlive(), record.startUs(), record.endUs(), gapNanos, marginNanos, spans,
                System.currentTimeMillis());
    }

    private static long nanos(Double seconds, double fallback) {
        double value = seconds == null || seconds < 0 ? fallback : seconds;
        return (long) (value * 1_000_000_000L);
    }
}
