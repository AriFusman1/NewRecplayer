package com.pcapplayer.playback;

import com.pcapplayer.playback.model.ItemRequest;

import java.util.Map;

/** One record of a batch run and how its replay went; guarded by its {@link BatchRun}. */
final class BatchSlot {

    final int index;
    final int batch;
    final ItemRequest request;
    String recordName;
    String sessionId;
    EBatchItemStatus status = EBatchItemStatus.PENDING;
    String failureCode;
    Map<String, Object> failureParams;
    long messagesSent;
    long totalMessages;

    BatchSlot(int index, int batch, ItemRequest request, String recordName) {
        this.index = index;
        this.batch = batch;
        this.request = request;
        this.recordName = recordName;
    }
}
