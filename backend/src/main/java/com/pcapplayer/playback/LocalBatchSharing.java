package com.pcapplayer.playback;

import com.pcapplayer.playback.model.BatchView;

import java.util.List;

/** One pod: no other pods' runs. */
final class LocalBatchSharing implements BatchSharing {

    @Override
    public void publish(BatchView view) {
        // nobody else to tell
    }

    @Override
    public void forget(String id) {
        // nothing was shared
    }

    @Override
    public List<BatchView> remote() {
        return List.of();
    }

    @Override
    public BatchView remote(String id) {
        return null;
    }

    @Override
    public void stopRemote(String id, String by) {
        throw BatchService.notFound(id);
    }
}
