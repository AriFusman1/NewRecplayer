package com.pcapplayer.playback;

import com.pcapplayer.playback.model.BatchView;

import java.util.List;

/**
 * Batch runs of the other pods. A run plays on the pod that started it; with several pods its view is published so
 * every pod can list it, and Stop all reaches the pod running it. With one pod there is nothing to share
 * ({@link #NONE}).
 */
public interface BatchSharing {

    BatchSharing NONE = new LocalBatchSharing();

    /** This pod's run changed. */
    void publish(BatchView view);

    /** This pod forgot a finished run. */
    void forget(String id);

    /** The other pods' runs. */
    List<BatchView> remote();

    /** Another pod's run, or null. */
    BatchView remote(String id);

    /**
     * Stops another pod's run.
     *
     * @throws com.pcapplayer.errorHandling.ApiException 404 BATCH_NOT_FOUND when no pod has it
     */
    void stopRemote(String id, String by);
}
