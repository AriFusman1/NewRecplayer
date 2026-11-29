package com.pcapplayer.playback;

import com.pcapplayer.playback.model.ItemRequest;
import com.pcapplayer.playback.model.SessionView;

import java.util.List;

/** One pod: every replay is the engine's. */
public final class LocalSessionControl implements SessionControl {

    private final ReplayEngine engine;

    public LocalSessionControl(ReplayEngine engine) {
        this.engine = engine;
    }

    @Override
    public List<SessionView> views() {
        return engine.views();
    }

    @Override
    public void stop(String sessionId, String requestedBy) {
        engine.stop(sessionId, requestedBy);
    }

    @Override
    public void seek(String sessionId, long positionUs, String requestedBy) {
        engine.seek(sessionId, positionUs, requestedBy);
    }

    @Override
    public SessionView updateUpcoming(String sessionId, Long currentSleepAfterMs, List<ItemRequest> upcoming) {
        return engine.updateUpcoming(sessionId, currentSleepAfterMs, upcoming);
    }

    @Override
    public int active() {
        return engine.activeReplays();
    }

    @Override
    public int max() {
        return engine.maxActiveReplays();
    }

    @Override
    public boolean anyRunningHere() {
        return engine.anyRunning();
    }
}
