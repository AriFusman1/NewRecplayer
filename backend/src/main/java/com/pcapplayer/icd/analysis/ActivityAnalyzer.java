package com.pcapplayer.icd.analysis;

import com.pcapplayer.icd.decode.DecodedMessage;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Finds the bursts of a recording: where the message graph rises above normal and when it returns to it.
 * <ul>
 *   <li>When the ICD has keep-alive types, normal is "only keep-alives": a burst is where messages of other types
 *       are, from the first to the last of them.</li>
 *   <li>Without keep-alive types, normal is the recording's usual rate: the median count per bin, over every bin
 *       from the first message to the last. A bin is busy when it has more than twice the median and at least
 *       {@value #MIN_EXTRA} messages more than it; a burst runs from the first message of its busy bins to the
 *       last.</li>
 * </ul>
 * Busy stretches closer than the gap are one burst. Messages are counted in bins of {@code binNanos}.
 */
public final class ActivityAnalyzer implements MessageAnalyzer {

    /** A busy bin has at least this many messages more than the median. */
    static final int MIN_EXTRA = 3;

    /** A burst, capture times in epoch nanos (both inclusive). */
    public record Burst(long startNanos, long endNanos) {
    }

    /** Per bin: messages, relevant messages, first and last message, first and last relevant message. */
    private static final int TOTAL = 0;
    private static final int RELEVANT = 1;
    private static final int FIRST = 2;
    private static final int LAST = 3;
    private static final int FIRST_RELEVANT = 4;
    private static final int LAST_RELEVANT = 5;

    private final Set<Long> keepAliveOpcodes;
    private final long binNanos;
    private final TreeMap<Long, long[]> bins = new TreeMap<>();

    /** @param keepAliveOpcodes the ICD's keep-alive types; empty = compare with the usual rate */
    public ActivityAnalyzer(Set<Long> keepAliveOpcodes, long binNanos) {
        if (binNanos <= 0) throw new IllegalArgumentException("binNanos must be positive");
        this.keepAliveOpcodes = Set.copyOf(keepAliveOpcodes);
        this.binNanos = binNanos;
    }

    @Override
    public void onMessage(DecodedMessage message) {
        long ts = message.captureTsNanos();
        long[] bin = bins.computeIfAbsent(Math.floorDiv(ts, binNanos), key -> newBin());
        bin[TOTAL]++;
        bin[FIRST] = Math.min(bin[FIRST], ts);
        bin[LAST] = Math.max(bin[LAST], ts);
        if (keepAliveOpcodes.contains(message.opcode())) return;
        bin[RELEVANT]++;
        bin[FIRST_RELEVANT] = Math.min(bin[FIRST_RELEVANT], ts);
        bin[LAST_RELEVANT] = Math.max(bin[LAST_RELEVANT], ts);
    }

    /** The bursts, in time order. */
    public List<Burst> bursts(long gapNanos) {
        if (bins.isEmpty()) return List.of();
        boolean byKeepAlives = !keepAliveOpcodes.isEmpty();
        long threshold = byKeepAlives ? 0 : threshold();
        List<Burst> bursts = new ArrayList<>();

        for (long[] bin : bins.values()) {
            boolean busy = byKeepAlives ? bin[RELEVANT] > 0 : bin[TOTAL] > threshold;
            if (!busy) continue;
            long start = byKeepAlives ? bin[FIRST_RELEVANT] : bin[FIRST];
            long end = byKeepAlives ? bin[LAST_RELEVANT] : bin[LAST];
            Burst last = bursts.isEmpty() ? null : bursts.get(bursts.size() - 1);

            if (last != null && start <= last.endNanos() + gapNanos) {
                bursts.set(bursts.size() - 1, new Burst(last.startNanos(), Math.max(last.endNanos(), end)));
            } else {
                bursts.add(new Burst(start, end));
            }
        }
        return bursts;
    }

    /** More than twice the median count per bin and at least {@link #MIN_EXTRA} above it (empty bins count as 0). */
    private long threshold() {
        long firstBin = bins.firstKey();
        long span = bins.lastKey() - firstBin + 1;
        long[] counts = new long[(int) Math.min(span, Integer.MAX_VALUE - 8)];

        for (Map.Entry<Long, long[]> entry : bins.entrySet()) {
            long index = entry.getKey() - firstBin;
            if (index < counts.length) counts[(int) index] = entry.getValue()[TOTAL];
        }
        Arrays.sort(counts);
        long median = counts[counts.length / 2];
        return Math.max(2 * median, median + MIN_EXTRA - 1);
    }

    private static long[] newBin() {
        return new long[]{0, 0, Long.MAX_VALUE, Long.MIN_VALUE, Long.MAX_VALUE, Long.MIN_VALUE};
    }
}
