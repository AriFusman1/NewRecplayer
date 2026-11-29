package com.pcapplayer.playback;

import com.pcapplayer.playback.model.BatchView;
import com.pcapplayer.playback.model.HistoryEntry;
import com.pcapplayer.playback.model.ItemRequest;
import com.pcapplayer.playback.model.SessionView;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

/**
 * The state of one batch run: its batches, and where each record stands. Guarded by {@code this}; the runner waits on
 * it for a batch to end, and finished items wake it.
 */
final class BatchRun {

    final String id = UUID.randomUUID().toString();
    final String name;
    final String startedBy;
    final long startedAtMs;
    final int batchSize;
    final double speed;
    final List<List<ItemRequest>> batches;
    private final List<BatchSlot> slots = new ArrayList<>();
    private EBatchStatus status = EBatchStatus.RUNNING;
    private int currentBatch;
    private String waitingFor;
    private boolean stopRequested;
    private String stoppedBy;
    private Long endedAtMs;

    BatchRun(String name, String startedBy, long startedAtMs, int batchSize, double speed, List<List<ItemRequest>> batches,
             Function<String, String> recordNames) {
        this.name = name;
        this.startedBy = startedBy;
        this.startedAtMs = startedAtMs;
        this.batchSize = batchSize;
        this.speed = speed;
        this.batches = batches;

        for (int b = 0; b < batches.size(); b++) {
            for (ItemRequest request : batches.get(b)) slots.add(new BatchSlot(slots.size(), b, request, recordNames.apply(request.recordId())));
        }
    }

    synchronized void waiting(int batch, String reason) {
        currentBatch = batch;
        waitingFor = reason;
    }

    /** The batch started: its replays, in the batch's order. */
    synchronized void started(int batch, List<SessionView> views) {
        currentBatch = batch;
        waitingFor = null;
        List<BatchSlot> members = batchSlots(batch);

        for (int i = 0; i < members.size() && i < views.size(); i++) {
            BatchSlot slot = members.get(i);
            SessionView view = views.get(i);
            slot.sessionId = view.id();
            slot.status = EBatchItemStatus.PLAYING;
            if (!view.items().isEmpty()) slot.recordName = view.items().get(0).recordName();
        }
    }

    /** The batch could not start: its records fail with the reason. */
    synchronized void failed(int batch, ReplayFailure failure) {
        waitingFor = null;

        for (BatchSlot slot : batchSlots(batch)) {
            slot.status = EBatchItemStatus.FAILED;
            slot.failureCode = failure.code();
            slot.failureParams = failure.params();
        }
        notifyAll();
    }

    /** A replay of this run ended; false when it is not one of this run's. */
    synchronized boolean finished(HistoryEntry entry) {
        for (BatchSlot slot : slots) {
            if (slot.sessionId == null || !slot.sessionId.equals(entry.sessionId())) continue;
            slot.status = switch (entry.result()) {
                case "COMPLETED" -> EBatchItemStatus.COMPLETED;
                case "STOPPED" -> EBatchItemStatus.STOPPED;
                default -> EBatchItemStatus.FAILED;
            };
            slot.failureCode = entry.failureCode();
            slot.failureParams = entry.failureParams();
            slot.messagesSent = entry.messagesSent();
            slot.totalMessages = entry.totalMessages();
            notifyAll();
            return true;
        }
        return false;
    }

    /** True once every record of the batch has ended. */
    synchronized boolean batchEnded(int batch) {
        return batchSlots(batch).stream().allMatch(slot -> slot.status.finished());
    }

    /** Waits up to {@code timeoutMs} for something to change (an item ended, a stop). */
    synchronized void await(long timeoutMs) throws InterruptedException {
        wait(timeoutMs);
    }

    /** Replays of the batch still playing. */
    synchronized List<String> playingSessions(int batch) {
        return batchSlots(batch).stream().filter(slot -> slot.status == EBatchItemStatus.PLAYING).map(slot -> slot.sessionId).toList();
    }

    /** A replay that ended without telling (its pod lost it): counted as failed. */
    synchronized void lost(String sessionId) {
        for (BatchSlot slot : slots) {
            if (sessionId.equals(slot.sessionId) && !slot.status.finished()) {
                slot.status = EBatchItemStatus.FAILED;
                slot.failureCode = "SESSION_NOT_FOUND";
            }
        }
        notifyAll();
    }

    /** Stop all: the current batch is stopped by the caller, the batches after it never start. */
    synchronized boolean requestStop(String by) {
        if (status != EBatchStatus.RUNNING || stopRequested) return false;
        stopRequested = true;
        stoppedBy = by;
        notifyAll();
        return true;
    }

    synchronized boolean stopRequested() {
        return stopRequested;
    }

    synchronized void end(long nowMs) {
        for (BatchSlot slot : slots) {
            if (slot.status == EBatchItemStatus.PENDING) slot.status = EBatchItemStatus.SKIPPED;
        }
        status = stopRequested ? EBatchStatus.STOPPED : EBatchStatus.DONE;
        currentBatch = batches.size();
        waitingFor = null;
        endedAtMs = nowMs;
        notifyAll();
    }

    synchronized boolean running() {
        return status == EBatchStatus.RUNNING;
    }

    /** When it ended, epoch ms; 0 while running. */
    synchronized long endedAtMsOrZero() {
        return endedAtMs == null ? 0 : endedAtMs;
    }

    synchronized BatchView view() {
        Map<EBatchItemStatus, Integer> counts = new EnumMap<>(EBatchItemStatus.class);
        List<BatchView.Item> items = new ArrayList<>();

        for (BatchSlot slot : slots) {
            counts.merge(slot.status, 1, Integer::sum);
            items.add(new BatchView.Item(slot.index, slot.batch, slot.request.recordId(), slot.recordName, slot.request.target().host(),
                    slot.request.target().port(), slot.sessionId, slot.status.name(), slot.failureCode, slot.failureParams,
                    slot.messagesSent, slot.totalMessages));
        }
        BatchView.Summary summary = new BatchView.Summary(slots.size(), count(counts, EBatchItemStatus.PENDING),
                count(counts, EBatchItemStatus.PLAYING), count(counts, EBatchItemStatus.COMPLETED), count(counts, EBatchItemStatus.FAILED),
                count(counts, EBatchItemStatus.STOPPED), count(counts, EBatchItemStatus.SKIPPED));
        return new BatchView(id, name, startedBy, startedAtMs, endedAtMs, status.name(), batchSize, speed, currentBatch, batches.size(),
                waitingFor, stoppedBy, items, summary, null);
    }

    private static int count(Map<EBatchItemStatus, Integer> counts, EBatchItemStatus status) {
        return counts.getOrDefault(status, 0);
    }

    private List<BatchSlot> batchSlots(int batch) {
        return slots.stream().filter(slot -> slot.batch == batch).toList();
    }
}
