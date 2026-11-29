package com.pcapplayer.recordManagement.service;

import com.pcapplayer.autotag.rules.PathPattern;
import com.pcapplayer.icd.analysis.TrackCountAnalyzer;
import com.pcapplayer.icd.decode.ScriptDecoder;
import com.pcapplayer.icd.model.IcdDefinition;
import com.pcapplayer.icd.model.IcdSettings;
import com.pcapplayer.pcapProcessing.script.ReplayScript;
import com.pcapplayer.recordManagement.model.Category;
import com.pcapplayer.recordManagement.model.Record;
import com.pcapplayer.recordManagement.model.TrackStats;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

import static com.pcapplayer.recordManagement.service.CatalogSupport.writeToStorage;

/**
 * How many distinct tracks each record has: the different values of its ICD's track ID field (set in the ICD's
 * settings) over the record's range.
 * <p>
 * The count is stored with the record ({@link TrackStats}): it survives restarts and every pod sees it. A record is
 * counted again only when its ICD, the ICD's track field or its range changed; the first search after such a change
 * counts the records concerned (4 at a time) and stores the results.
 */
public class TrackCountService {

    private static final Logger LOG = Logger.getLogger(TrackCountService.class.getName());
    private static final int THREADS = 4;

    /** A record to count, with what it is counted by. */
    private record Pending(Record record, Category category, IcdDefinition icd, IcdSettings settings) {
    }

    private final CatalogSupport catalog;
    private final RecordDecodeService decoding;
    private final IcdService icds;

    TrackCountService(CatalogSupport catalog, RecordDecodeService decoding, IcdService icds) {
        this.catalog = catalog;
        this.decoding = decoding;
        this.icds = icds;
    }

    /** Record id → distinct tracks, for every record whose ICD has a track ID field (others are left out). */
    public Map<String, Integer> counts() {
        Map<String, Integer> counts = new ConcurrentHashMap<>();
        List<Pending> pending = new ArrayList<>();

        for (Record record : catalog.repo.records()) {
            Category category = catalog.repo.category(record.categoryId());
            String icdId = record.effectiveIcdId(category);
            if (icdId == null) continue;
            IcdSettings settings = icds.settingsOrEmpty(icdId);
            IcdDefinition icd = settings.countsTracks() ? icds.find(icdId) : null;
            if (icd == null) continue;
            TrackStats stored = record.trackStats();

            if (stored != null && stored.matches(icdId, settings.trackOpcode(), settings.trackIdPath(), record.startUs(), record.endUs())) {
                counts.put(record.id(), stored.count());
            } else {
                pending.add(new Pending(record, category, icd, settings));
            }
        }
        if (!pending.isEmpty()) store(countAll(pending), counts);
        Map<String, Integer> ordered = new LinkedHashMap<>();

        catalog.repo.records().forEach(record -> {
            Integer count = counts.get(record.id());
            if (count != null) ordered.put(record.id(), count);
        });
        return ordered;
    }

    /** Saves the new counts on their records (unless a record changed meanwhile), in one catalog write. */
    private void store(Map<String, TrackStats> counted, Map<String, Integer> counts) {
        counted.forEach((id, stats) -> counts.put(id, stats.count()));

        catalog.mutate(() -> {
            for (Map.Entry<String, TrackStats> entry : counted.entrySet()) {
                Record current = catalog.repo.record(entry.getKey());
                TrackStats stats = entry.getValue();
                if (current == null || current.startUs() != stats.startUs() || current.endUs() != stats.endUs()) continue;
                writeToStorage(() -> catalog.repo.putRecord(current.withTrackStats(stats)));
            }
        });
    }

    private Map<String, TrackStats> countAll(List<Pending> pending) {
        Map<String, TrackStats> counted = new ConcurrentHashMap<>();
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(THREADS, pending.size()));

        try {
            List<Future<?>> futures = new ArrayList<>();
            for (Pending item : pending) futures.add(pool.submit(() -> counted.put(item.record().id(), countOne(item))));

            for (Future<?> future : futures) {
                try {
                    future.get();
                } catch (ExecutionException e) {
                    LOG.log(Level.WARNING, "Counting tracks failed", e.getCause());
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            pool.shutdownNow();
        }
        return counted;
    }

    private TrackStats countOne(Pending item) {
        Record record = item.record();
        IcdSettings settings = item.settings();
        ReplayScript script = decoding.scriptOf(record, item.category(), record.startUs(), record.endUs());
        TrackCountAnalyzer tracks = new TrackCountAnalyzer(settings.trackOpcode(), new PathPattern(settings.trackIdPath())::matches);
        ScriptDecoder.decode(script, TimeUnit.MICROSECONDS.toNanos(record.startUs()), item.icd(), tracks);
        return new TrackStats(item.icd().id(), settings.trackOpcode(), settings.trackIdPath(), record.startUs(), record.endUs(),
                tracks.count(), System.currentTimeMillis());
    }
}
