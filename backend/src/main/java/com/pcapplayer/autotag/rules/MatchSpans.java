package com.pcapplayer.autotag.rules;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * The times of one condition's counted messages, kept as spans: a message closer than the gap to a span joins it.
 * Messages come almost in time order, so normally only the last span grows; {@link #spans} sorts and joins the rest.
 */
final class MatchSpans {

    /** A span of capture times, epoch nanos (both inclusive). */
    record Span(long startNanos, long endNanos) {
    }

    private final long gapNanos;
    private final List<long[]> spans = new ArrayList<>();

    MatchSpans(long gapNanos) {
        this.gapNanos = gapNanos;
    }

    void add(long tsNanos) {
        if (!spans.isEmpty()) {
            long[] last = spans.get(spans.size() - 1);

            if (tsNanos >= last[0] - gapNanos && tsNanos <= last[1] + gapNanos) {
                last[0] = Math.min(last[0], tsNanos);
                last[1] = Math.max(last[1], tsNanos);
                return;
            }
        }
        spans.add(new long[]{tsNanos, tsNanos});
    }

    List<Span> spans() {
        return join(spans.stream().map(span -> new Span(span[0], span[1])).toList(), gapNanos);
    }

    /** Sorts the spans and joins the ones closer than {@code gapNanos}. */
    static List<Span> join(List<Span> spans, long gapNanos) {
        List<Span> sorted = new ArrayList<>(spans);
        sorted.sort(Comparator.comparingLong(Span::startNanos));
        List<Span> joined = new ArrayList<>();

        for (Span span : sorted) {
            Span last = joined.isEmpty() ? null : joined.get(joined.size() - 1);

            if (last != null && span.startNanos() <= last.endNanos() + gapNanos) {
                joined.set(joined.size() - 1, new Span(last.startNanos(), Math.max(last.endNanos(), span.endNanos())));
            } else {
                joined.add(span);
            }
        }
        return joined;
    }
}
