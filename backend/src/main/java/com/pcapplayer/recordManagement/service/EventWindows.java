package com.pcapplayer.recordManagement.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Finds the windows where at least {@code minRecords} different records have relevant data at the same time: a sweep
 * over the records' relevant parts. A window starts when the K-th record joins and ends when fewer than K remain;
 * it lists every record that had relevant data in it.
 */
final class EventWindows {

    /** A relevant part of one record, epoch µs. */
    record Part(String recordId, long startUs, long endUs) {
    }

    /** Records with relevant data together, epoch µs. */
    record Window(long fromUs, long toUs, Set<String> recordIds) {
    }

    /** A part starting (+1) or ending (-1); at the same time, starts come first so touching parts count together. */
    private record Edge(long atUs, int delta, String recordId) {
    }

    private EventWindows() {
    }

    static List<Window> find(List<Part> parts, int minRecords) {
        List<Edge> edges = new ArrayList<>();

        for (Part part : parts) {
            edges.add(new Edge(part.startUs(), 1, part.recordId()));
            edges.add(new Edge(part.endUs(), -1, part.recordId()));
        }
        edges.sort(Comparator.comparingLong(Edge::atUs).thenComparing(Comparator.comparingInt(Edge::delta).reversed()));
        Map<String, Integer> active = new HashMap<>();
        List<Window> windows = new ArrayList<>();
        Set<String> members = null;
        long openedAt = 0;

        for (Edge edge : edges) {
            if (edge.delta() > 0) {
                active.merge(edge.recordId(), 1, Integer::sum);

                if (members == null && active.size() >= minRecords) {
                    members = new LinkedHashSet<>(active.keySet());
                    openedAt = edge.atUs();
                } else if (members != null) {
                    members.add(edge.recordId());
                }
            } else {
                active.computeIfPresent(edge.recordId(), (id, count) -> count > 1 ? count - 1 : null);

                if (members != null && active.size() < minRecords) {
                    windows.add(new Window(openedAt, edge.atUs(), members));
                    members = null;
                }
            }
        }
        return windows;
    }
}
