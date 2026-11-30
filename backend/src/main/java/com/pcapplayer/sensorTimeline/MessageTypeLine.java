package com.pcapplayer.sensorTimeline;

import com.pcapplayer.recordManagement.model.Category;

import java.util.Arrays;
import java.util.Map;

/** One archive sensor's message type while its files are added up: slots of decoded messages into the graph's bins. */
record MessageTypeLine(String server, int port, String sensor, Category category, long opcode, String name, long[] counts) {

    /** Adds a file's slots (epoch µs / {@link ArchiveMessageCounts#SLOT_US}) that fall in the graph's range. */
    void add(Map<Long, Long> slots, TimeBins bins) {
        for (Map.Entry<Long, Long> slot : slots.entrySet()) {
            int bin = bins.indexOf(slot.getKey() * ArchiveMessageCounts.SLOT_US);
            if (bin >= 0) counts[bin] += slot.getValue();
        }
    }

    long total() {
        return Arrays.stream(counts).sum();
    }
}
