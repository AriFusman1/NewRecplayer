package com.pcapplayer.playback.model;

import java.util.List;
import java.util.Map;

/**
 * A batch run for the UI and scripts: records played in batches of up to {@code batchSize} ("Play together" groups),
 * one batch after another.
 *
 * @param status       RUNNING | DONE | STOPPED (Stop all)
 * @param endedAtMs    null while running
 * @param currentBatch the batch playing or about to play (0-based); {@code batchCount} once done
 * @param waitingFor   while a batch waits to start: why (ACTIVE_LIMIT, TARGET_BUSY); null otherwise
 * @param pod          the pod running it (null with one pod)
 */
public record BatchView(String id, String name, String startedBy, long startedAtMs, Long endedAtMs, String status,
                        int batchSize, double speed, int currentBatch, int batchCount, String waitingFor, String stoppedBy,
                        List<Item> items, Summary summary, String pod) {

    /**
     * One record of the run.
     *
     * @param batch     which batch it is in (0-based)
     * @param status    PENDING | PLAYING | COMPLETED | FAILED | STOPPED | SKIPPED (not started: stopped before its batch)
     * @param sessionId its replay, once its batch started
     */
    public record Item(int index, int batch, String recordId, String recordName, String host, int port, String sessionId,
                       String status, String failureCode, Map<String, Object> failureParams, long messagesSent, long totalMessages) {
    }

    /** Items by status. */
    public record Summary(int total, int pending, int playing, int completed, int failed, int stopped, int skipped) {
    }

    public BatchView withPod(String newPod) {
        return new BatchView(id, name, startedBy, startedAtMs, endedAtMs, status, batchSize, speed, currentBatch, batchCount,
                waitingFor, stoppedBy, items, summary, newPod);
    }
}
