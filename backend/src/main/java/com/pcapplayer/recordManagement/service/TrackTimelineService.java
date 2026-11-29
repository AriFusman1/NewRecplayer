package com.pcapplayer.recordManagement.service;

import com.pcapplayer.autotag.rules.PathPattern;
import com.pcapplayer.errorHandling.ApiException;
import com.pcapplayer.icd.analysis.TrackSamplesAnalyzer;
import com.pcapplayer.icd.analysis.TrackTimeline;
import com.pcapplayer.icd.decode.ScriptDecoder;
import com.pcapplayer.icd.model.IcdDefinition;
import com.pcapplayer.icd.model.IcdSettings;
import com.pcapplayer.pcapProcessing.script.ReplayScript;
import com.pcapplayer.recordManagement.model.Category;
import com.pcapplayer.recordManagement.model.Record;

import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Tracks over time in one record (its ICD's track ID field, set in the ICD's settings): distinct tracks per time bin
 * for a graph, and the window of N minutes with the most distinct tracks, to cut the record to.
 */
public class TrackTimelineService {

    static final int DEFAULT_BINS = 60;
    static final int MAX_BINS = 1000;

    /** One bin, epoch µs. */
    public record Bin(long startUs, long endUs, int tracks, int reports) {
    }

    /** @param totalTracks distinct tracks over the whole record */
    public record Timeline(String recordId, String icdId, long startUs, long endUs, int totalTracks, List<Bin> bins) {
    }

    /** The busiest window, epoch µs. */
    public record Busiest(String recordId, long startUs, long endUs, int tracks, int totalTracks) {
    }

    private final CatalogSupport catalog;
    private final RecordDecodeService decoding;
    private final IcdService icds;

    TrackTimelineService(CatalogSupport catalog, RecordDecodeService decoding, IcdService icds) {
        this.catalog = catalog;
        this.decoding = decoding;
        this.icds = icds;
    }

    /** @param binCount bins over the record (default 60, at most 1000) */
    public Timeline timeline(String recordId, Integer binCount) {
        int count = binCount == null ? DEFAULT_BINS : binCount;
        if (count < 1 || count > MAX_BINS) throw ApiException.badRequest("INVALID_BINS", "bins must be 1.." + MAX_BINS);
        Record record = catalog.requireRecord(recordId);
        Samples found = samples(record);
        List<Bin> bins = TrackTimeline.bins(found.samples(), nanos(record.startUs()), nanos(record.endUs()), count).stream()
                .map(bin -> new Bin(micros(bin.startNanos()), micros(bin.endNanos()), bin.tracks(), bin.reports()))
                .toList();
        return new Timeline(record.id(), found.icdId(), record.startUs(), record.endUs(), distinct(found.samples()), bins);
    }

    /** The {@code minutes}-long window with the most distinct tracks (fractions allowed). */
    public Busiest busiest(String recordId, Double minutes) {
        if (minutes == null || !(minutes > 0)) throw ApiException.badRequest("INVALID_WINDOW", "minutes must be more than 0");
        Record record = catalog.requireRecord(recordId);
        Samples found = samples(record);
        long windowNanos = (long) (minutes * TimeUnit.MINUTES.toNanos(1));
        TrackTimeline.Window window = TrackTimeline.busiest(found.samples(), windowNanos, nanos(record.startUs()), nanos(record.endUs()));
        return new Busiest(record.id(), micros(window.startNanos()), micros(window.endNanos()), window.tracks(), distinct(found.samples()));
    }

    private record Samples(String icdId, List<TrackTimeline.Sample> samples) {
    }

    private Samples samples(Record record) {
        Category category = catalog.requireCategory(record.categoryId());
        String icdId = record.effectiveIcdId(category);
        IcdSettings settings = icdId == null ? null : icds.settingsOrEmpty(icdId);
        IcdDefinition icd = settings != null && settings.countsTracks() ? icds.find(icdId) : null;

        if (icd == null) {
            throw ApiException.unprocessable("NO_TRACK_FIELD", Map.of("name", record.name()),
                    "The record's ICD has no track ID field (set it on the ICDs page)");
        }
        ReplayScript script = decoding.scriptOf(record, category, record.startUs(), record.endUs());
        TrackSamplesAnalyzer tracks = new TrackSamplesAnalyzer(settings.trackOpcode(), new PathPattern(settings.trackIdPath())::matches);
        ScriptDecoder.decode(script, nanos(record.startUs()), icd, tracks);
        return new Samples(icd.id(), tracks.samples());
    }

    private static int distinct(List<TrackTimeline.Sample> samples) {
        return (int) samples.stream().map(TrackTimeline.Sample::trackId).distinct().count();
    }

    private static long nanos(long us) {
        return TimeUnit.MICROSECONDS.toNanos(us);
    }

    private static long micros(long nanos) {
        return TimeUnit.NANOSECONDS.toMicros(nanos);
    }
}
