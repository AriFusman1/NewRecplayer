package com.pcapplayer.recordManagement.service;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Windows where several records have relevant data together. */
class EventWindowsTest {

    private static EventWindows.Part part(String record, long start, long end) {
        return new EventWindows.Part(record, start, end);
    }

    @Test
    void theWindowIsWhereTwoRecordsOverlap() {
        List<EventWindows.Window> windows = EventWindows.find(List.of(part("north", 10, 50), part("south", 30, 80)), 2);

        assertEquals(List.of(new EventWindows.Window(30, 50, Set.of("north", "south"))), windows);
    }

    @Test
    void aRecordJoiningLaterIsListedToo() {
        List<EventWindows.Window> windows = EventWindows.find(List.of(part("north", 10, 100), part("south", 20, 90), part("east", 40, 60)), 2);

        assertEquals(1, windows.size());
        assertEquals(20, windows.get(0).fromUs());
        assertEquals(90, windows.get(0).toUs());
        assertEquals(Set.of("north", "south", "east"), windows.get(0).recordIds());
    }

    @Test
    void separateMomentsAreSeparateWindows() {
        List<EventWindows.Window> windows = EventWindows.find(List.of(part("a", 0, 10), part("b", 5, 15), part("a", 100, 110), part("c", 105, 120)), 2);

        assertEquals(2, windows.size());
        assertEquals(Set.of("a", "b"), windows.get(0).recordIds());
        assertEquals(Set.of("a", "c"), windows.get(1).recordIds());
    }

    @Test
    void oneRecordAloneIsNoEventAndTheThresholdCounts() {
        assertTrue(EventWindows.find(List.of(part("a", 0, 10), part("a", 5, 20)), 2).isEmpty(), "two parts of the same record");
        assertTrue(EventWindows.find(List.of(part("a", 0, 10), part("b", 5, 15)), 3).isEmpty(), "needs three");
        assertEquals(1, EventWindows.find(List.of(part("a", 0, 10), part("b", 10, 20)), 2).size(), "touching parts count together");
    }
}
