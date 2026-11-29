package com.pcapplayer.playback;

/** Where one record of a batch run stands. */
public enum EBatchItemStatus {
    PENDING,
    PLAYING,
    COMPLETED,
    FAILED,
    STOPPED,
    /** Never started: the run was stopped before its batch. */
    SKIPPED;

    public boolean finished() {
        return this != PENDING && this != PLAYING;
    }
}
