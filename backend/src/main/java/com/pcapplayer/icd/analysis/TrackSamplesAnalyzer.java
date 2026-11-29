package com.pcapplayer.icd.analysis;

import com.pcapplayer.icd.decode.DecodedMessage;
import com.pcapplayer.icd.decode.FieldValue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Collects every track ID report of a recording with its capture time, for {@link TrackTimeline}: the values of a
 * track ID field in one message type (every element of an array field counts, like {@link TrackCountAnalyzer}).
 */
public final class TrackSamplesAnalyzer implements MessageAnalyzer {

    private final long opcode;
    private final Predicate<String> idPath;
    private final List<TrackTimeline.Sample> samples = new ArrayList<>();

    public TrackSamplesAnalyzer(long opcode, Predicate<String> idPath) {
        this.opcode = opcode;
        this.idPath = idPath;
    }

    @Override
    public void onMessage(DecodedMessage message) {
        if (message.opcode() != opcode) return;

        for (Map.Entry<String, FieldValue> field : message.fields().entrySet()) {
            if (idPath.test(field.getKey()) && field.getValue().value() != null) {
                samples.add(new TrackTimeline.Sample(message.captureTsNanos(), String.valueOf(field.getValue().value())));
            }
        }
    }

    public List<TrackTimeline.Sample> samples() {
        return List.copyOf(samples);
    }
}
