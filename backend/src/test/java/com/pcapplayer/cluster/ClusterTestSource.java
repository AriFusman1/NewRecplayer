package com.pcapplayer.cluster;

import com.pcapplayer.pcapProcessing.script.EConnectionMode;
import com.pcapplayer.pcapProcessing.script.Histogram;
import com.pcapplayer.pcapProcessing.script.ReplayScript;
import com.pcapplayer.pcapProcessing.script.ScriptStep;
import com.pcapplayer.playback.model.ScriptSource;

import java.util.List;

/**
 * Recordings for the cluster tests, decided by the id: "listen-*" is a TCP client (it waits for the service to
 * connect, so it keeps its slot until stopped); anything else is UDP lasting 20 s (it keeps playing).
 */
final class ClusterTestSource implements ScriptSource {

    private static final long SECOND = 1_000_000_000L;

    @Override
    public RecordInfo describe(String recordId) {
        EConnectionMode mode = recordId.startsWith("listen") ? EConnectionMode.TCP_CLIENT : EConnectionMode.UDP_SERVER;
        return new RecordInfo(recordId, recordId, "category", mode);
    }

    @Override
    public Prepared prepare(String recordId) {
        List<ScriptStep> steps = List.of(new ScriptStep.Send(0, new byte[]{1}), new ScriptStep.Send(19 * SECOND, new byte[]{2}));
        ReplayScript script = new ReplayScript(describe(recordId).mode(), steps, 2, 2, 20 * SECOND);
        return new Prepared(describe(recordId), 0, script, Histogram.of(script, 10), null);
    }
}
