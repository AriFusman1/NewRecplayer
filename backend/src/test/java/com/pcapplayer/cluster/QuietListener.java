package com.pcapplayer.cluster;

import com.pcapplayer.playback.model.HistoryEntry;
import com.pcapplayer.playback.model.ReplayListener;

import java.util.Map;

/** A replay listener that ignores everything (the cluster tests look at the engines and the database). */
final class QuietListener implements ReplayListener {

    @Override
    public void sessionsChanged() {
    }

    @Override
    public void notice(String level, String code, Map<String, Object> params, String sessionId, String startedBy) {
    }

    @Override
    public void itemFinished(HistoryEntry entry) {
    }
}
