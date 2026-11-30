package com.pcapplayer.playback.model;

import java.util.Map;

/**
 * One finished run of one record.
 *
 * @param result      COMPLETED | STOPPED | FAILED
 * @param failureCode    set when FAILED (see {@link ReplayFailure})
 * @param missedMessages not delivered because a keep-trying TCP replay had no connection at the time
 * @param playlist    null for a single replay
 * @param speed       how fast it played (1 = as recorded); null in entries from before speeds existed
 * @param sessionId   the session that played it (Now Playing's id); null in entries from before it was recorded
 */
public record HistoryEntry(String id, String recordId, String recordName, String categoryName, String mode,
                           String target, String startedBy, long startedAtMs, long endedAtMs,
                           long messagesSent, long missedMessages, long totalMessages, long bytesSent,
                           String result, String stoppedBy, String failureCode, Map<String, Object> failureParams,
                           PlaylistRef playlist, Double speed, String sessionId) {

    /** @param name the saved playlist's name when it was started from one; null for an unsaved draft (and older entries) */
    public record PlaylistRef(String sessionId, int index, int total, String name) {
    }
}
