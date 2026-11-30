package com.pcapplayer.uploadHandling;

import java.nio.file.Path;

/**
 * Uploads with several pods: a file stays on the pod that received it; saving it as a record may be asked of another
 * pod, which then fetches it from the first. With one pod ({@link #NONE}) there is nothing to share.
 */
public interface UploadSharing {

    /** One pod. */
    UploadSharing NONE = new LocalUploadSharing();

    /** A new upload on this pod: the other pods can now find it. */
    default void registered(UploadService.Upload upload) {
    }

    /**
     * An upload this pod does not have: copied from the pod that has it into {@code target}.
     *
     * @return the upload (with {@code target} as its path), or null when no pod has it
     */
    default UploadService.Upload fetch(String id, Path target) {
        return null;
    }

    /** The upload was saved or discarded: nobody needs to find it anymore. */
    default void removed(String id) {
    }
}
