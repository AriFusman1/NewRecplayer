package com.pcapplayer.recordManagement.service;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.pcapplayer.autotag.rules.PathPattern;
import com.pcapplayer.icd.analysis.TrackCountAnalyzer;
import com.pcapplayer.icd.decode.ScriptDecoder;
import com.pcapplayer.icd.model.IcdDefinition;
import com.pcapplayer.icd.model.IcdSettings;
import com.pcapplayer.pcapProcessing.script.ReplayScript;
import com.pcapplayer.recordManagement.model.Category;
import com.pcapplayer.recordManagement.model.Record;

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

/**
 * How many distinct tracks each record has: the different values of its ICD's track ID field (set in the ICD's
 * settings) over the record's range.
 * <p>
 * Counting decodes the record, so results are cached (Caffeine) by record, its last change, the ICD and the track
 * field: editing the record, changing its ICD or the field counts again; the next request reuses the rest. The cache
 * is in memory only, so the first request after a restart counts every record again (in parallel).
 */
public class TrackCountService {

    private static final Logger LOG = Logger.getLogger(TrackCountService.class.getName());
    private static final int MAX_CACHED = 100_000;
    private static final int THREADS = 4;

    private record Key(String recordId, long updatedAtMs, String icdId, long opcode, String path) {
    }

    /** A record still to count, with what it is counted by. */
    private record Pending(Record record, Category category, IcdDefinition icd, IcdSettings settings, Key key) {
    }

    private final CatalogSupport catalog;
    private final RecordDecodeService decoding;
    private final IcdService icds;
    private final Cache<Key, Integer> cache = Caffeine.newBuilder().maximumSize(MAX_CACHED).executor(Runnable::run).build();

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
            Key key = new Key(record.id(), record.updatedAtMs(), icdId, settings.trackOpcode(), settings.trackIdPath());
            Integer cached = cache.getIfPresent(key);
            if (cached != null) counts.put(record.id(), cached);
            else pending.add(new Pending(record, category, icd, settings, key));
        }
        if (!pending.isEmpty()) countAll(pending, counts);
        Map<String, Integer> ordered = new LinkedHashMap<>();

        catalog.repo.records().forEach(record -> {
            Integer count = counts.get(record.id());
            if (count != null) ordered.put(record.id(), count);
        });
        return ordered;
    }

    private void countAll(List<Pending> pending, Map<String, Integer> counts) {
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(THREADS, pending.size()));

        try {
            List<Future<?>> futures = new ArrayList<>();
            for (Pending item : pending) futures.add(pool.submit(() -> countOne(item, counts)));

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
    }

    private void countOne(Pending item, Map<String, Integer> counts) {
        Record record = item.record();
        ReplayScript script = decoding.scriptOf(record, item.category(), record.startUs(), record.endUs());
        TrackCountAnalyzer tracks = new TrackCountAnalyzer(item.settings().trackOpcode(), new PathPattern(item.settings().trackIdPath())::matches);
        ScriptDecoder.decode(script, TimeUnit.MICROSECONDS.toNanos(record.startUs()), item.icd(), tracks);
        cache.put(item.key(), tracks.count());
        counts.put(record.id(), tracks.count());
    }
}
