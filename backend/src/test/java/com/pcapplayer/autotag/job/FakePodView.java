package com.pcapplayer.autotag.job;

import com.fasterxml.jackson.databind.JsonNode;
import com.pcapplayer.common.Json;

/** One pod's view of a {@link FakeJobCluster}: forwarded requests call the owner pod's service directly. */
final class FakePodView implements JobCluster {

    private final String pod;
    private final FakeJobCluster cluster;

    FakePodView(String pod, FakeJobCluster cluster) {
        this.pod = pod;
        this.cluster = cluster;
    }

    @Override
    public String podId() {
        return pod;
    }

    @Override
    public boolean alive(String other) {
        return !cluster.isDead(other);
    }

    @Override
    public String addressOf(String other) {
        return cluster.isDead(other) ? null : other + ":1";
    }

    @Override
    public JsonNode forward(String other, String method, String path, Object body) {
        TagJobService owner = cluster.service(other);
        String jobId = path.split("/")[3]; // /internal/tag-jobs/{id}/start|cancel
        TagJob answer = path.endsWith("/start") ? owner.start(jobId) : owner.cancel(jobId);
        return Json.MAPPER.valueToTree(answer);
    }
}
