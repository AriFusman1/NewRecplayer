package com.pcapplayer.autotag.job;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Jobs with several pods: a job runs on the pod that created it (its local files are stored there). Requests about it
 * that reach another pod are sent to that pod; a job whose pod died is failed. With one pod ({@link #NONE}) every job
 * is this pod's.
 */
public interface JobCluster {

    /** One pod. */
    JobCluster NONE = new LocalJobCluster();

    /** This pod's id, or null with one pod. */
    default String podId() {
        return null;
    }

    /** True when the pod is running (with one pod, always). */
    default boolean alive(String pod) {
        return true;
    }

    /** host:port of a living pod, or null. */
    default String addressOf(String pod) {
        return null;
    }

    /** The secret internal calls carry. */
    default String secret() {
        return null;
    }

    /** Sends a request to another pod's internal API and returns its answer (its errors are thrown as they are). */
    default JsonNode forward(String pod, String method, String path, Object body) {
        throw new IllegalStateException("One pod: nothing to forward to");
    }
}
