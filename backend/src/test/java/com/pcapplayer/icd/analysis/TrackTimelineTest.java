package com.pcapplayer.icd.analysis;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Distinct tracks per bin, and the busiest window. */
class TrackTimelineTest {

    private static TrackTimeline.Sample at(long ts, String id) {
        return new TrackTimeline.Sample(ts, id);
    }

    @Test
    void binsCountDistinctTracksAndReports() {
        List<TrackTimeline.Bin> bins = TrackTimeline.bins(List.of(at(0, "a"), at(1, "a"), at(2, "b"), at(5, "c"), at(10, "c")), 0, 10, 2);

        assertEquals(2, bins.size());
        assertEquals(new TrackTimeline.Bin(0, 5, 2, 3), bins.get(0));
        assertEquals(new TrackTimeline.Bin(5, 10, 1, 2), bins.get(1), "a sample on the end goes to the last bin");
    }

    @Test
    void samplesOutsideTheRangeAreIgnored() {
        List<TrackTimeline.Bin> bins = TrackTimeline.bins(List.of(at(-1, "a"), at(11, "b"), at(4, "c")), 0, 10, 1);

        assertEquals(List.of(new TrackTimeline.Bin(0, 10, 1, 1)), bins);
    }

    @Test
    void theBusiestWindowHasTheMostDistinctTracks() {
        List<TrackTimeline.Sample> samples = List.of(at(0, "a"), at(10, "a"), at(50, "b"), at(55, "c"), at(58, "d"), at(90, "e"));

        TrackTimeline.Window window = TrackTimeline.busiest(samples, 10, 0, 100);

        assertEquals(new TrackTimeline.Window(50, 60, 3), window);
    }

    @Test
    void repeatsOfOneTrackCountOnce() {
        List<TrackTimeline.Sample> samples = List.of(at(0, "a"), at(1, "a"), at(2, "a"), at(3, "a"), at(40, "b"), at(45, "c"));

        assertEquals(40, TrackTimeline.busiest(samples, 10, 0, 100).startNanos());
    }

    @Test
    void theWindowStaysInsideTheRange() {
        TrackTimeline.Window window = TrackTimeline.busiest(List.of(at(95, "a"), at(98, "b")), 10, 0, 100);

        assertEquals(new TrackTimeline.Window(90, 100, 2), window);
    }

    @Test
    void aShortRangeIsReturnedWholeAndNoSamplesStartAtTheRange() {
        assertEquals(new TrackTimeline.Window(0, 5, 2), TrackTimeline.busiest(List.of(at(1, "a"), at(2, "b")), 10, 0, 5));
        assertEquals(new TrackTimeline.Window(20, 30, 0), TrackTimeline.busiest(List.of(), 10, 20, 100));
    }
}
