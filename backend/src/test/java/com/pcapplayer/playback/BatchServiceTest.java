package com.pcapplayer.playback;

import com.pcapplayer.errorHandling.ApiException;
import com.pcapplayer.playback.model.BatchView;
import com.pcapplayer.playback.model.HistoryEntry;
import com.pcapplayer.playback.model.ItemRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.DatagramSocket;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static com.pcapplayer.playback.ReplayTestKit.freePort;
import static com.pcapplayer.playback.ReplayTestKit.listen;
import static com.pcapplayer.playback.ReplayTestKit.udp;
import static com.pcapplayer.playback.ReplayTestKit.udpReceiver;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Batch runs on a real engine (records of {@link ReplayTestKit.FakeSource}: a UDP record plays for 250 ms, a
 * "listen-*" record waits for a connection, a "bad-*" record cannot be read).
 */
class BatchServiceTest {

    private final ReplayTestKit.RecordingListener listener = new ReplayTestKit.RecordingListener();
    private final List<AutoCloseable> cleanup = new ArrayList<>();
    private final ReplayEngine engine = ReplayTestKit.engine(listener, 2, 60_000);
    private BatchService batches = service(BatchService.Settings.defaults());

    private BatchService service(BatchService.Settings settings) {
        return new BatchService(engine, id -> "name of " + id, BatchSharing.NONE, settings, Clock.systemUTC());
    }

    @AfterEach
    void tearDown() throws Exception {
        engine.stopAll("test");
        await("all replays ended", () -> engine.activeReplays() == 0);
        for (AutoCloseable closeable : cleanup) closeable.close();
    }

    private BatchView start(List<ItemRequest> items, int batchSize) {
        return batches.start(new BatchService.StartRequest(items, batchSize, false, "Nightly", "dana", null));
    }

    private BatchView awaitEnd(String id) {
        await("the run ended", () -> !"RUNNING".equals(batches.get(id).status()));
        return batches.get(id);
    }

    @Test
    void recordsPlayInBatchesOneAfterAnother() throws Exception {
        List<ItemRequest> items = new ArrayList<>();
        for (int i = 0; i < 5; i++) items.add(udp("udp-" + i, udpReceiver(cleanup)));
        AtomicInteger mostAtOnce = new AtomicInteger();
        engine.onItemFinished(entry -> mostAtOnce.accumulateAndGet(engine.activeReplays(), Math::max));

        BatchView started = start(items, 2);
        assertEquals("RUNNING", started.status());
        assertEquals(3, started.batchCount());
        BatchView done = awaitEnd(started.id());

        assertEquals("DONE", done.status());
        assertEquals(new BatchView.Summary(5, 0, 0, 5, 0, 0, 0), done.summary());
        assertEquals(List.of(0, 0, 1, 1, 2), done.items().stream().map(BatchView.Item::batch).toList());
        assertTrue(mostAtOnce.get() <= 2, "never more than one batch at a time");
        assertTrue(done.items().stream().allMatch(item -> item.messagesSent() == 3 && item.totalMessages() == 3));
        assertEquals("udp-0", done.items().get(0).recordName(), "the replay's name once it played");
        List<HistoryEntry> history = listener.finished();
        assertTrue(endOf(history, done, 0) <= startOf(history, done, 1), "batch 2 starts after batch 1 ended");
        assertTrue(endOf(history, done, 1) <= startOf(history, done, 2));
    }

    private static long startOf(List<HistoryEntry> history, BatchView run, int batch) {
        return history.stream().filter(entry -> inBatch(entry, run, batch)).mapToLong(HistoryEntry::startedAtMs).min().orElseThrow();
    }

    private static long endOf(List<HistoryEntry> history, BatchView run, int batch) {
        return history.stream().filter(entry -> inBatch(entry, run, batch)).mapToLong(HistoryEntry::endedAtMs).max().orElseThrow();
    }

    private static boolean inBatch(HistoryEntry entry, BatchView run, int batch) {
        return run.items().stream().anyMatch(item -> item.batch() == batch && entry.sessionId().equals(item.sessionId()));
    }

    @Test
    void aRecordThatFailsIsReportedAndTheRunGoesOn() throws Exception {
        BatchView done = awaitEnd(start(List.of(udp("bad-1", udpReceiver(cleanup)), udp("udp-2", udpReceiver(cleanup))), 1).id());

        assertEquals("DONE", done.status());
        assertEquals("FAILED", done.items().get(0).status());
        assertEquals("PREPARE_FAILED", done.items().get(0).failureCode());
        assertEquals("COMPLETED", done.items().get(1).status());
        assertEquals(1, done.summary().failed());
    }

    @Test
    void aBatchThatCannotStartFailsItsRecords() throws Exception {
        DatagramSocket shared = udpReceiver(cleanup);

        BatchView done = awaitEnd(start(List.of(udp("udp-1", shared), udp("udp-2", shared), udp("udp-3", udpReceiver(cleanup))), 2).id());

        assertEquals(List.of("FAILED", "FAILED", "COMPLETED"), done.items().stream().map(BatchView.Item::status).toList());
        assertEquals("DUPLICATE_TARGET", done.items().get(0).failureCode(), "two records of one batch on one target");
    }

    @Test
    void spreadPortsLetsRecordsShareATarget() throws Exception {
        DatagramSocket first = udpReceiver(cleanup);
        BatchView started = batches.start(new BatchService.StartRequest(List.of(udp("udp-1", first), udp("udp-2", first)), 2, true,
                null, "dana", null));

        assertEquals(List.of(first.getLocalPort(), first.getLocalPort() + 1), started.items().stream().map(BatchView.Item::port).toList());
        assertEquals("Batch run", started.name());
    }

    @Test
    void stopAllStopsTheBatchAndSkipsTheRest() throws Exception {
        List<ItemRequest> items = List.of(listen("listen-1", freePort()), listen("listen-2", freePort()), udp("udp-3", udpReceiver(cleanup)));
        BatchView started = start(items, 2);
        await("the first batch plays", () -> batches.get(started.id()).summary().playing() == 2);

        batches.stop(started.id(), "noa");
        BatchView stopped = awaitEnd(started.id());

        assertEquals("STOPPED", stopped.status());
        assertEquals("noa", stopped.stoppedBy());
        assertEquals(List.of("STOPPED", "STOPPED", "SKIPPED"), stopped.items().stream().map(BatchView.Item::status).toList());
        batches.stop(started.id(), "again"); // a finished run: nothing happens
    }

    @Test
    void aBatchWaitsForFreeSlots() throws Exception {
        String blocker = engine.start(List.of(listen("listen-blocker", freePort())), false, "other").id();
        BatchView started = start(List.of(udp("udp-1", udpReceiver(cleanup)), udp("udp-2", udpReceiver(cleanup))), 2);

        await("waiting for slots", () -> "ACTIVE_LIMIT".equals(batches.get(started.id()).waitingFor()));
        engine.stop(blocker, "other");
        BatchView done = awaitEnd(started.id());

        assertEquals(2, done.summary().completed());
        assertNull(done.waitingFor());
    }

    @Test
    void waitingForSlotsEnds() throws Exception {
        batches = service(new BatchService.Settings(300, TimeUnit.HOURS.toMillis(1), 50));
        engine.start(List.of(listen("listen-blocker", freePort())), false, "other");

        BatchView done = awaitEnd(start(List.of(udp("udp-1", udpReceiver(cleanup)), udp("udp-2", udpReceiver(cleanup))), 2).id());

        assertEquals("ACTIVE_LIMIT", done.items().get(0).failureCode());
        assertEquals(2, done.summary().failed());
    }

    @Test
    void wrongRequestsAndUnknownRuns() throws Exception {
        ItemRequest one = udp("udp-1", udpReceiver(cleanup));

        assertEquals("EMPTY_BATCH", assertThrows(ApiException.class, () -> start(List.of(), 2)).code());
        assertEquals("INVALID_BATCH_SIZE", assertThrows(ApiException.class, () -> start(List.of(one), 0)).code());
        assertEquals("INVALID_BATCH_SIZE", assertThrows(ApiException.class, () -> start(List.of(one), 3)).code(), "above the replay limit");
        assertEquals(Map.of("max", 2), assertThrows(ApiException.class, () -> start(List.of(one), 3)).params());
        assertEquals("INVALID_SPEED", assertThrows(ApiException.class,
                () -> batches.start(new BatchService.StartRequest(List.of(one), 1, false, null, "dana", 1000.0))).code());
        assertEquals("BATCH_NOT_FOUND", assertThrows(ApiException.class, () -> batches.get("nope")).code());
        assertEquals("BATCH_NOT_FOUND", assertThrows(ApiException.class, () -> batches.stop("nope", "dana")).code());
    }

    @Test
    void runsAreListedNewestFirst() throws Exception {
        BatchView first = awaitEnd(start(List.of(udp("udp-1", udpReceiver(cleanup))), 1).id());
        Thread.sleep(5);
        BatchView second = awaitEnd(start(List.of(udp("udp-2", udpReceiver(cleanup))), 1).id());

        assertEquals(List.of(second.id(), first.id()), batches.views().stream().map(BatchView::id).toList());
        assertFalse(batches.anyRunning());
    }

    private static void await(String what, BooleanSupplier condition) {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);

        while (!condition.getAsBoolean()) {
            assertTrue(System.nanoTime() < end, "timed out waiting for: " + what);
            ReplayTestKit.sleep(10);
        }
    }
}
