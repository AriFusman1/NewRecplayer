package com.pcapplayer.autotag.job;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Pods for job tests without a database: each pod's {@link TagJobService} is registered here, and a forwarded request
 * calls the owner's service directly (as its internal route would).
 */
final class FakeJobCluster {

    private final Map<String, TagJobService> services = new ConcurrentHashMap<>();
    private final Set<String> dead = ConcurrentHashMap.newKeySet();

    void register(String pod, TagJobService service) {
        services.put(pod, service);
    }

    void kill(String pod) {
        dead.add(pod);
    }

    /** The view one pod has of the cluster. */
    JobCluster as(String pod) {
        return new FakePodView(pod, this);
    }

    boolean isDead(String pod) {
        return dead.contains(pod);
    }

    TagJobService service(String pod) {
        return services.get(pod);
    }
}
