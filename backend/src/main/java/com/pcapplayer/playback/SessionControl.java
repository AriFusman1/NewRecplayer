package com.pcapplayer.playback;

import com.pcapplayer.playback.model.ItemRequest;
import com.pcapplayer.playback.model.SessionView;

import java.util.List;

/**
 * Watching and steering running replays, wherever they run. With one pod this is the engine itself
 * ({@link LocalSessionControl}); with several pods, replays of other pods are shown too and actions on them are sent
 * to the pod that runs them.
 */
public interface SessionControl {

    /** Every running replay, oldest first. */
    List<SessionView> views();

    void stop(String sessionId, String requestedBy);

    /** Jumps a session's current item to another position (µs from its range start). */
    void seek(String sessionId, long positionUs, String requestedBy);

    /** Edits a running playlist: everything after the current item is replaced. */
    SessionView updateUpcoming(String sessionId, Long currentSleepAfterMs, List<ItemRequest> upcoming);

    /** Replays running now, all pods. */
    int active();

    /** The limit for {@link #active()}. */
    int max();

    /** True while some replay of this pod is running (the live view then refreshes on its own). */
    boolean anyRunningHere();
}
