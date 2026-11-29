package com.pcapplayer.icd.analysis;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Cutting a recording into the parts with relevant data. */
class RelevantPartsTest {

    private static final long S = 1_000_000_000L;

    private static List<Long> seconds(long... values) {
        return java.util.Arrays.stream(values).map(value -> value * S).boxed().toList();
    }

    @Test
    void messagesCloserThanTheGapMakeOnePart() {
        List<RelevantParts.Part> parts = RelevantParts.split(seconds(100, 105, 112, 300, 301), 30 * S, 5 * S, 0, 0, 1000 * S);

        assertEquals(List.of(new RelevantParts.Part(95 * S, 117 * S, 3), new RelevantParts.Part(295 * S, 306 * S, 2)), parts);
    }

    @Test
    void partsStayInsideTheRecording() {
        List<RelevantParts.Part> parts = RelevantParts.split(seconds(1, 998), 30 * S, 5 * S, 0, 0, 1000 * S);

        assertEquals(0, parts.get(0).startNanos(), "not before the start");
        assertEquals(1000 * S, parts.get(1).endNanos(), "not after the end");
    }

    @Test
    void partsThatOverlapOnceWidenedAreJoined() {
        // 40 s apart (more than the gap) but the 25 s margins overlap
        List<RelevantParts.Part> parts = RelevantParts.split(seconds(100, 140), 30 * S, 25 * S, 0, 0, 1000 * S);

        assertEquals(List.of(new RelevantParts.Part(75 * S, 165 * S, 2)), parts);
    }

    @Test
    void shortPartsAreDropped() {
        List<RelevantParts.Part> parts = RelevantParts.split(seconds(100, 500, 501, 502), 30 * S, 1 * S, 3 * S, 0, 1000 * S);

        assertEquals(1, parts.size(), "the lone message at 100 s makes a 2 s part");
        assertEquals(499 * S, parts.get(0).startNanos());
    }

    @Test
    void orderDoesNotMatterAndNothingGivesNothing() {
        assertEquals(RelevantParts.split(seconds(100, 105), 30 * S, 0, 0, 0, 1000 * S),
                RelevantParts.split(seconds(105, 100), 30 * S, 0, 0, 0, 1000 * S));
        assertTrue(RelevantParts.split(List.of(), 30 * S, 5 * S, 0, 0, 1000 * S).isEmpty());
    }
}
