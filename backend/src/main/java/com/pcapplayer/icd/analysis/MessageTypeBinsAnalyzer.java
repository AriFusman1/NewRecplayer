package com.pcapplayer.icd.analysis;

import com.pcapplayer.icd.decode.DecodedMessage;
import com.pcapplayer.pcapProcessing.script.EConnectionMode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;

/**
 * Decoded messages of one service port per message type and time bin, for a graph line per type. The port is the side
 * the connection mode plays (destination or source). One analyzer can take several decodes (stretches of a sensor's
 * recordings); their messages add up.
 */
public final class MessageTypeBinsAnalyzer implements MessageAnalyzer {

    /** One message type and its messages per bin. */
    public record TypeBins(long opcode, String name, long[] counts) {

        public long total() {
            long total = 0;
            for (long count : counts) total += count;
            return total;
        }
    }

    private final EConnectionMode mode;
    private final int port;
    private final long fromUs;
    private final long binUs;
    private final int bins;
    private final Map<Long, TypeBins> types = new TreeMap<>();

    /** @param fromUs the first bin's start, epoch µs; {@code bins} bins of {@code binUs} each */
    public MessageTypeBinsAnalyzer(EConnectionMode mode, int port, long fromUs, long binUs, int bins) {
        if (binUs <= 0 || bins <= 0) throw new IllegalArgumentException("binUs and bins must be positive");
        this.mode = mode;
        this.port = port;
        this.fromUs = fromUs;
        this.binUs = binUs;
        this.bins = bins;
    }

    @Override
    public void onMessage(DecodedMessage message) {
        if (message.flow() == null) return;
        int messagePort = mode.filterOnDestination() ? message.flow().dstPort() : message.flow().srcPort();
        if (messagePort != port) return;
        long timeUs = TimeUnit.NANOSECONDS.toMicros(message.captureTsNanos());
        if (timeUs < fromUs) return;
        long bin = (timeUs - fromUs) / binUs;
        if (bin >= bins) return;
        types.computeIfAbsent(message.opcode(), opcode -> new TypeBins(opcode, message.name(), new long[bins])).counts()[(int) bin]++;
    }

    /** The types seen, by opcode. */
    public List<TypeBins> types() {
        return new ArrayList<>(types.values());
    }
}
