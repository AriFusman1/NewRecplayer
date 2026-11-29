package com.pcapplayer.icd.analysis;

import java.util.ArrayList;
import java.util.List;

/**
 * Splits a recording into the parts that hold relevant data: relevant messages (not keep-alives) closer than
 * {@code gap} belong to one part; each part is widened by {@code margin} on both sides (within the range), parts that
 * then overlap are joined, and parts shorter than {@code minLength} are dropped.
 */
public final class RelevantParts {

    /**
     * One part.
     *
     * @param startNanos    epoch nanos, inclusive
     * @param endNanos      epoch nanos, inclusive
     * @param relevantCount relevant messages inside it
     */
    public record Part(long startNanos, long endNanos, int relevantCount) {

        public long lengthNanos() {
            return endNanos - startNanos;
        }
    }

    private RelevantParts() {
    }

    /**
     * @param relevantNanos capture times of the relevant messages, in any order
     * @param rangeStart    the recording's start: no part begins before it
     * @param rangeEnd      the recording's end: no part ends after it
     */
    public static List<Part> split(List<Long> relevantNanos, long gap, long margin, long minLength, long rangeStart, long rangeEnd) {
        List<Long> times = relevantNanos.stream().sorted().toList();
        List<Part> raw = new ArrayList<>();
        int i = 0;

        while (i < times.size()) {
            long first = times.get(i);
            long last = first;
            int count = 1;

            while (i + count < times.size() && times.get(i + count) - last <= gap) {
                last = times.get(i + count);
                count++;
            }
            raw.add(new Part(Math.max(rangeStart, first - margin), Math.min(rangeEnd, last + margin), count));
            i += count;
        }
        List<Part> joined = new ArrayList<>();

        for (Part part : raw) {
            Part previous = joined.isEmpty() ? null : joined.get(joined.size() - 1);

            if (previous != null && part.startNanos() <= previous.endNanos()) {
                joined.set(joined.size() - 1, new Part(previous.startNanos(), Math.max(previous.endNanos(), part.endNanos()),
                        previous.relevantCount() + part.relevantCount()));
            } else {
                joined.add(part);
            }
        }
        return joined.stream().filter(part -> part.lengthNanos() >= minLength).toList();
    }
}
