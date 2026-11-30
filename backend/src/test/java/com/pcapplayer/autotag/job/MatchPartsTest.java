package com.pcapplayer.autotag.job;

import com.pcapplayer.autotag.rules.MatchRange;
import com.pcapplayer.icd.analysis.ActivityAnalyzer;
import com.pcapplayer.pcapProcessing.summary.CaptureSummary;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link FileTagger#matchParts}: the stretches where rules matched, widened by the margins, as records. */
class MatchPartsTest {

    private static final long SECOND_US = 1_000_000;
    private static final long SECOND_NANOS = TimeUnit.SECONDS.toNanos(1);
    /** The capture runs from 0 s to 600 s. */
    private static final CaptureSummary SUMMARY = new CaptureSummary("pcap", 0, 0, 600 * SECOND_US, 0, 0, List.of(), List.of(), 1, new long[0]);

    private static MatchRange range(long fromSeconds, long toSeconds, String... rules) {
        return new MatchRange(fromSeconds * SECOND_NANOS, toSeconds * SECOND_NANOS, List.of(rules));
    }

    @Test
    void eachStretchGetsTheMarginsAndItsOwnRules() {
        List<FileTagger.MatchPart> parts = FileTagger.matchParts(List.of(range(100, 130, "Rocket"), range(300, 310, "Rocket", "Salvo")),
                List.of(), new MatchRanges(5, 20, 30), SUMMARY);

        assertEquals(List.of(new FileTagger.MatchPart(95 * SECOND_US, 150 * SECOND_US, List.of("Rocket")),
                new FileTagger.MatchPart(295 * SECOND_US, 330 * SECOND_US, List.of("Rocket", "Salvo"))), parts);
    }

    @Test
    void partsStayInsideTheCapture() {
        List<FileTagger.MatchPart> parts = FileTagger.matchParts(List.of(range(2, 10, "Rocket"), range(590, 599, "Rocket")),
                List.of(), new MatchRanges(10, 10, 30), SUMMARY);

        assertEquals(0, parts.get(0).startUs());
        assertEquals(600 * SECOND_US, parts.get(1).endUs());
    }

    @Test
    void stretchesWhoseMarginsOverlapBecomeOneRecordWithTheRulesOfBoth() {
        List<FileTagger.MatchPart> parts = FileTagger.matchParts(List.of(range(100, 110, "Rocket"), range(140, 150, "Salvo")),
                List.of(), new MatchRanges(10, 20, 15), SUMMARY);

        assertEquals(List.of(new FileTagger.MatchPart(90 * SECOND_US, 170 * SECOND_US, List.of("Rocket", "Salvo"))), parts);
    }

    @Test
    void aSalvoStartsWhereTheActivityRisesAndEndsWhereItReturnsToNormal() {
        // the rule matched from 120 s to 130 s, inside a burst of activity from 100 s to 160 s; another burst has no match
        List<FileTagger.MatchPart> parts = FileTagger.matchParts(List.of(range(120, 130, "Rocket")),
                List.of(burst(100, 160), burst(300, 350)), new MatchRanges(5, 5, 30), SUMMARY);

        assertEquals(List.of(new FileTagger.MatchPart(95 * SECOND_US, 165 * SECOND_US, List.of("Rocket"))), parts);
    }

    @Test
    void aMatchOutsideEveryBurstKeepsItsOwnStretch() {
        List<FileTagger.MatchPart> parts = FileTagger.matchParts(List.of(range(200, 210, "Rocket")),
                List.of(burst(100, 160)), new MatchRanges(0, 0, 30), SUMMARY);

        assertEquals(List.of(new FileTagger.MatchPart(200 * SECOND_US, 210 * SECOND_US, List.of("Rocket"))), parts);
    }

    @Test
    void twoMatchesInOneBurstAreOneSalvo() {
        List<FileTagger.MatchPart> parts = FileTagger.matchParts(List.of(range(110, 115, "Rocket"), range(140, 145, "Aircraft")),
                List.of(burst(100, 160)), new MatchRanges(0, 0, 10), SUMMARY);

        assertEquals(List.of(new FileTagger.MatchPart(100 * SECOND_US, 160 * SECOND_US, List.of("Rocket", "Aircraft"))), parts);
    }

    private static ActivityAnalyzer.Burst burst(long fromSeconds, long toSeconds) {
        return new ActivityAnalyzer.Burst(fromSeconds * SECOND_NANOS, toSeconds * SECOND_NANOS);
    }

    @Test
    void zeroMarginsKeepTheStretchesExactly() {
        assertEquals(List.of(new FileTagger.MatchPart(100 * SECOND_US, 110 * SECOND_US, List.of("Rocket"))),
                FileTagger.matchParts(List.of(range(100, 110, "Rocket")), List.of(), new MatchRanges(0, 0, 1), SUMMARY));
    }

    @Test
    void validValues() {
        assertTrue(new MatchRanges(0, 0, 0.5).valid());
        assertTrue(new MatchRanges(3600, 3600, 3600).valid());
        assertFalse(new MatchRanges(5, 5, 0).valid(), "the gap must be above 0");
        assertFalse(new MatchRanges(-1, 5, 30).valid());
        assertFalse(new MatchRanges(5, 3601, 30).valid());
        assertFalse(new MatchRanges(Double.NaN, 5, 30).valid());
    }
}
