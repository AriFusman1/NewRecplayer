package com.pcapplayer.playback;

import com.pcapplayer.pcapProcessing.script.EConnectionMode;
import com.pcapplayer.pcapProcessing.script.ReplayScript;
import com.pcapplayer.pcapProcessing.script.ScriptStep;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Faster replays: the same steps in the same order, each at its recorded offset divided by the speed. */
class ItemPlayerSpeedTest {

    private static final long MS = 1_000_000;

    /** 11 messages, 100 ms apart: 1 s of recording. */
    private static ReplayScript script() {
        List<ScriptStep> steps = new ArrayList<>();
        for (int i = 0; i <= 10; i++) steps.add(new ScriptStep.Send(i * 100 * MS, new byte[]{(byte) i}));
        return new ReplayScript(EConnectionMode.UDP_SERVER, steps, steps.size(), steps.size(), 1000 * MS);
    }

    @Test
    void fourTimesFasterTakesAQuarterOfTheTime() throws Exception {
        ReplayScript script = script();
        TimedTransport transport = new TimedTransport();
        Control control = new Control();
        ItemProgress progress = new ItemProgress(script.durationNanos(), script.messageCount(), 4);
        long started = System.nanoTime();

        CompletableFuture.runAsync(() -> {
            control.bind(Thread.currentThread());
            ItemPlayer.play(script, transport, control, progress, state -> { }, (level, code, params) -> { }, null, false, 0, 4);
        }).get(5, TimeUnit.SECONDS);
        long tookMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);

        assertEquals(List.of(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10), transport.order(), "every message, in order");
        assertTrue(tookMs >= 240 && tookMs < 600, "1 s of recording at 4x took " + tookMs + " ms");
        long lastMs = TimeUnit.NANOSECONDS.toMillis(transport.sentAt.get(10) - transport.sentAt.get(0));
        assertTrue(lastMs >= 240 && lastMs <= 300, "the last message left " + lastMs + " ms after the first (recorded: 1000 ms)");
        assertEquals(1000 * MS, progress.positionNanos(), "the position is in recorded time: at the end");
        assertEquals(11, progress.sentMessages());
    }

    @Test
    void normalSpeedIsTheDefault() {
        assertEquals(250 * MS, ItemPlayer.wall(1000 * MS, 4));
        assertEquals(1000 * MS, ItemPlayer.wall(1000 * MS, 1));
        assertEquals(1000 * MS, new ItemProgress(1000 * MS, 1).durationNanos());
    }
}
