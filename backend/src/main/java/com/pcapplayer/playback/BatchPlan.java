package com.pcapplayer.playback;

import com.pcapplayer.playback.model.ItemRequest;
import com.pcapplayer.playback.model.Target;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** How a batch run's records are split into batches, and how the records of one batch get their own ports. */
public final class BatchPlan {

    static final int MAX_PORT = 65_535;

    private BatchPlan() {
    }

    /** Consecutive batches of {@code size} records in the given order; the last may be smaller. */
    public static List<List<ItemRequest>> split(List<ItemRequest> items, int size) {
        List<List<ItemRequest>> batches = new ArrayList<>();

        for (int i = 0; i < items.size(); i += size) {
            batches.add(List.copyOf(items.subList(i, Math.min(items.size(), i + size))));
        }
        return batches;
    }

    /**
     * Gives every record of a batch its own target: a record whose host and port are already taken in the batch gets
     * the next port that is free in it (records of one group cannot share a target).
     *
     * @throws ReplayFailure INVALID_TARGET when the ports run out above 65535
     */
    public static List<ItemRequest> spreadPorts(List<ItemRequest> batch) {
        Set<String> taken = new HashSet<>();
        List<ItemRequest> spread = new ArrayList<>();

        for (ItemRequest item : batch) {
            Target target = item.target();
            int port = target.port();

            while (!taken.add(key(target.host(), port))) {
                port++;
                if (port > MAX_PORT) throw new ReplayFailure("INVALID_TARGET", Map.of("port", port), "No free port above " + target.port());
            }
            spread.add(port == target.port() ? item : new ItemRequest(item.recordId(), new Target(target.host(), port), item.sleepAfterMs()));
        }
        return spread;
    }

    private static String key(String host, int port) {
        return (host == null ? "" : host.trim().toLowerCase()) + ":" + port;
    }
}
