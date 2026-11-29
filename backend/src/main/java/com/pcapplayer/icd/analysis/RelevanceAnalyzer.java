package com.pcapplayer.icd.analysis;

import com.pcapplayer.icd.decode.DecodedMessage;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Tells relevant data from keep-alives: counts the messages per type and splits them into the ICD's
 * keep-alive types and everything else. A recording is relevant in a time range when it has at least one
 * message there that is not a keep-alive.
 */
public final class RelevanceAnalyzer implements MessageAnalyzer {

    /** One message type: how many, and whether it is a keep-alive type. */
    public record TypeCount(long opcode, String name, long count, boolean keepAlive) {
    }

    private final Set<Long> keepAliveOpcodes;
    private final Map<Long, TypeCount> counts = new TreeMap<>();
    private long relevant;
    private long keepAlive;
    private final List<Long> relevantTimes = new ArrayList<>();
    private long firstRelevantNanos = Long.MAX_VALUE;
    private long lastRelevantNanos = Long.MIN_VALUE;

    public RelevanceAnalyzer(Set<Long> keepAliveOpcodes) {
        this.keepAliveOpcodes = Set.copyOf(keepAliveOpcodes);
    }

    @Override
    public void onMessage(DecodedMessage message) {
        boolean isKeepAlive = keepAliveOpcodes.contains(message.opcode());
        counts.merge(message.opcode(), new TypeCount(message.opcode(), message.name(), 1, isKeepAlive),
                (old, one) -> new TypeCount(old.opcode(), old.name(), old.count() + 1, old.keepAlive()));

        if (isKeepAlive) {
            keepAlive++;
            return;
        }
        relevant++;
        relevantTimes.add(message.captureTsNanos());
        firstRelevantNanos = Math.min(firstRelevantNanos, message.captureTsNanos());
        lastRelevantNanos = Math.max(lastRelevantNanos, message.captureTsNanos());
    }

    public boolean relevant() {
        return relevant > 0;
    }

    public long relevantCount() {
        return relevant;
    }

    public long keepAliveCount() {
        return keepAlive;
    }

    /** Capture time of the first relevant message, epoch nanos; meaningless when nothing is relevant. */
    public long firstRelevantNanos() {
        return firstRelevantNanos;
    }

    public long lastRelevantNanos() {
        return lastRelevantNanos;
    }

    /** Capture times of the relevant messages, in the order they were decoded. */
    public List<Long> relevantTimes() {
        return List.copyOf(relevantTimes);
    }

    /** The parts of the recording that hold relevant data ({@link RelevantParts}). */
    public List<RelevantParts.Part> parts(long gapNanos, long marginNanos, long minLengthNanos, long rangeStart, long rangeEnd) {
        return RelevantParts.split(relevantTimes, gapNanos, marginNanos, minLengthNanos, rangeStart, rangeEnd);
    }

    /** Sorted by opcode. */
    public List<TypeCount> counts() {
        return new ArrayList<>(counts.values());
    }
}
