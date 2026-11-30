package com.pcapplayer.autotag.rules;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MatchSpansTest {

    private static List<MatchSpans.Span> spans(long gap, long... times) {
        MatchSpans spans = new MatchSpans(gap);

        for (long time : times) {
            spans.add(time);
        }
        return spans.spans();
    }

    @Test
    void messagesCloserThanTheGapFormOneSpan() {
        assertEquals(List.of(new MatchSpans.Span(0, 30), new MatchSpans.Span(100, 110)), spans(10, 0, 10, 20, 30, 100, 110));
    }

    @Test
    void exactlyTheGapApartStillJoins() {
        assertEquals(List.of(new MatchSpans.Span(0, 20)), spans(10, 0, 10, 20));
        assertEquals(2, spans(10, 0, 11).size());
    }

    @Test
    void messagesOutOfOrderEndInTheRightSpans() {
        assertEquals(List.of(new MatchSpans.Span(0, 20), new MatchSpans.Span(100, 100)), spans(10, 10, 100, 0, 20));
    }

    @Test
    void joinMergesOverlappingAndCloseSpans() {
        List<MatchSpans.Span> joined = MatchSpans.join(List.of(new MatchSpans.Span(50, 60), new MatchSpans.Span(0, 10),
                new MatchSpans.Span(5, 30), new MatchSpans.Span(200, 210)), 20);

        assertEquals(List.of(new MatchSpans.Span(0, 60), new MatchSpans.Span(200, 210)), joined);
    }

    @Test
    void noMessagesNoSpans() {
        assertEquals(List.of(), spans(10));
    }
}
