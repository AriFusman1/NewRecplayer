package com.pcapplayer.playback;

import java.util.List;

/**
 * What replays share with other pods: the global replay limit and the targets in use. With one pod there is nothing
 * to share ({@link #NONE}); the engine's own counters and locks are enough. With several pods (a shared database)
 * every slot and target is also recorded there, so the limit and TARGET_BUSY hold across the cluster.
 */
public interface ReplayCoordination {

    /** One pod: nothing to coordinate. */
    ReplayCoordination NONE = new LocalReplayCoordination();

    /**
     * Takes {@code count} slots of the cluster-wide limit {@code max}, or none.
     *
     * @return tokens to give back with {@link #releaseSlots}
     * @throws ReplayFailure ACTIVE_LIMIT
     */
    default List<String> takeSlots(int count, int max) {
        return List.of();
    }

    default void releaseSlots(List<String> tokens) {
    }

    /** Replays running in the whole cluster, or -1 when only this pod counts. */
    default int activeCount() {
        return -1;
    }

    /**
     * Reserves a target for a session (after the engine reserved it locally).
     *
     * @throws ReplayFailure TARGET_BUSY when a session of another pod holds it
     */
    default void acquireTarget(String targetKey, String sessionId, String startedBy) {
    }

    default void releaseTarget(String targetKey, String sessionId) {
    }

    /** Gives back every target the session still holds (it ended). */
    default void releaseSession(String sessionId) {
    }
}
