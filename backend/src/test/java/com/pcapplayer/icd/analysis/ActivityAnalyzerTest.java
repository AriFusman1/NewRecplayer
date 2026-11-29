package com.pcapplayer.icd.analysis;

import com.pcapplayer.icd.decode.DecodedMessage;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ActivityAnalyzerTest {

    private static final long SECOND = TimeUnit.SECONDS.toNanos(1);
    private static final long KEEP_ALIVE = 1;
    private static final long TRACK = 2;

    private static DecodedMessage message(long opcode, long tsNanos) {
        return new DecodedMessage(opcode, "m" + opcode, 0, null, tsNanos, 0, 0, 0, 0, Map.of(), Map.of(), List.of());
    }

    /** One keep-alive per second for {@code seconds} seconds. */
    private static void keepAlives(ActivityAnalyzer analyzer, int seconds) {
        for (int i = 0; i < seconds; i++) {
            analyzer.onMessage(message(KEEP_ALIVE, i * SECOND));
        }
    }

    @Test
    void withKeepAliveTypesABurstIsWhereOtherMessagesAre() {
        ActivityAnalyzer analyzer = new ActivityAnalyzer(Set.of(KEEP_ALIVE), SECOND);
        keepAlives(analyzer, 600);

        for (long t = 100; t <= 140; t += 2) {
            analyzer.onMessage(message(TRACK, t * SECOND + 300));
        }
        analyzer.onMessage(message(TRACK, 400 * SECOND));

        assertEquals(List.of(new ActivityAnalyzer.Burst(100 * SECOND + 300, 140 * SECOND + 300),
                new ActivityAnalyzer.Burst(400 * SECOND, 400 * SECOND)), analyzer.bursts(30 * SECOND));
        assertEquals(1, analyzer.bursts(500 * SECOND).size(), "a pause shorter than the gap keeps one burst");
    }

    @Test
    void withoutKeepAliveTypesABurstIsWhereTheRateRisesAboveNormal() {
        ActivityAnalyzer analyzer = new ActivityAnalyzer(Set.of(), SECOND);
        keepAlives(analyzer, 600); // normal: 1 message per second

        for (long t = 200; t < 230; t++) {
            for (int i = 1; i <= 10; i++) {
                analyzer.onMessage(message(TRACK, t * SECOND + i * 1_000_000));
            }
        }

        List<ActivityAnalyzer.Burst> bursts = analyzer.bursts(5 * SECOND);
        assertEquals(1, bursts.size());
        assertEquals(200 * SECOND, bursts.get(0).startNanos(), "starts with the first message of the first busy second");
        assertEquals(229 * SECOND + 10_000_000, bursts.get(0).endNanos(), "ends with the last message of the last busy second");
    }

    @Test
    void aSteadyRateHasNoBurst() {
        ActivityAnalyzer analyzer = new ActivityAnalyzer(Set.of(), SECOND);
        keepAlives(analyzer, 300);
        assertEquals(List.of(), analyzer.bursts(5 * SECOND));
    }

    @Test
    void aSmallRiseIsNotABurst() {
        ActivityAnalyzer analyzer = new ActivityAnalyzer(Set.of(), SECOND);
        keepAlives(analyzer, 300);
        analyzer.onMessage(message(TRACK, 100 * SECOND + 5)); // 2 messages in one second: twice normal, but only 1 more
        analyzer.onMessage(message(TRACK, 150 * SECOND + 5));
        analyzer.onMessage(message(TRACK, 150 * SECOND + 6)); // 3 in one second: 2 more than normal, still under 3 more

        assertEquals(List.of(), analyzer.bursts(5 * SECOND));
    }

    @Test
    void noMessagesNoBursts() {
        assertEquals(List.of(), new ActivityAnalyzer(Set.of(KEEP_ALIVE), SECOND).bursts(SECOND));
        assertEquals(List.of(), new ActivityAnalyzer(Set.of(), SECOND).bursts(SECOND));
    }
}
