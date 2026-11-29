package com.pcapplayer.icd.analysis;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Tracks over time, from the track reports of a recording ({@link TrackSamplesAnalyzer}): distinct tracks per time
 * bin, and the window of a given length with the most distinct tracks.
 */
public final class TrackTimeline {

    /** One track ID reported at one time, epoch nanos. */
    public record Sample(long tsNanos, String trackId) {
    }

    /** A time bin, epoch nanos: distinct tracks and track reports in it. */
    public record Bin(long startNanos, long endNanos, int tracks, int reports) {
    }

    /** The busiest window, epoch nanos, and its distinct tracks. */
    public record Window(long startNanos, long endNanos, int tracks) {
    }

    private TrackTimeline() {
    }

    /** {@code binCount} equal bins over [rangeStart, rangeEnd]; a sample on the end goes to the last bin. */
    public static List<Bin> bins(List<Sample> samples, long rangeStart, long rangeEnd, int binCount) {
        int count = Math.max(1, binCount);
        long span = Math.max(1, rangeEnd - rangeStart);
        List<Set<String>> ids = new ArrayList<>();
        int[] reports = new int[count];

        for (int i = 0; i < count; i++) ids.add(new HashSet<>());

        for (Sample sample : samples) {
            if (sample.tsNanos() < rangeStart || sample.tsNanos() > rangeEnd) continue;
            int index = (int) Math.min(count - 1, (sample.tsNanos() - rangeStart) * (double) count / span);
            ids.get(index).add(sample.trackId());
            reports[index]++;
        }
        List<Bin> bins = new ArrayList<>();

        for (int i = 0; i < count; i++) {
            long start = rangeStart + Math.round(span * (double) i / count);
            long end = i == count - 1 ? rangeEnd : rangeStart + Math.round(span * (double) (i + 1) / count);
            bins.add(new Bin(start, end, ids.get(i).size(), reports[i]));
        }
        return bins;
    }

    /**
     * The window of {@code windowNanos} inside [rangeStart, rangeEnd] with the most distinct tracks (the earliest of
     * equals). A range not longer than the window is returned whole; with no samples the window starts at the range.
     */
    public static Window busiest(List<Sample> samples, long windowNanos, long rangeStart, long rangeEnd) {
        List<Sample> sorted = samples.stream()
                .filter(sample -> sample.tsNanos() >= rangeStart && sample.tsNanos() <= rangeEnd)
                .sorted(Comparator.comparingLong(Sample::tsNanos))
                .toList();

        if (rangeEnd - rangeStart <= windowNanos) {
            return new Window(rangeStart, rangeEnd, (int) sorted.stream().map(Sample::trackId).distinct().count());
        }
        Map<String, Integer> inWindow = new HashMap<>();
        int left = 0;
        int best = 0;
        long bestStart = rangeStart;

        for (Sample sample : sorted) {
            inWindow.merge(sample.trackId(), 1, Integer::sum);

            while (sample.tsNanos() - sorted.get(left).tsNanos() > windowNanos) {
                inWindow.computeIfPresent(sorted.get(left).trackId(), (id, n) -> n > 1 ? n - 1 : null);
                left++;
            }
            if (inWindow.size() > best) {
                best = inWindow.size();
                bestStart = sorted.get(left).tsNanos();
            }
        }
        long start = Math.min(bestStart, rangeEnd - windowNanos); // keeps the window inside the range
        return new Window(start, start + windowNanos, best);
    }
}
