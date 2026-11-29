package com.pcapplayer.icd.analysis;

import com.pcapplayer.icd.decode.DecodedMessage;
import com.pcapplayer.icd.decode.FieldValue;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Counts the distinct tracks in a recording: the different values of a track ID field in one message type. With
 * a field inside an array ({@code targets[*].targetId}) every element counts, so a report of 3 targets brings 3 IDs.
 */
public final class TrackCountAnalyzer implements MessageAnalyzer {

    private final long opcode;
    private final Predicate<String> idPath;
    private final Set<String> ids = new HashSet<>();

    /** @param idPath tells the decoded field paths that hold a track ID ({@code targets[2].targetId} for {@code targets[*].targetId}) */
    public TrackCountAnalyzer(long opcode, Predicate<String> idPath) {
        this.opcode = opcode;
        this.idPath = idPath;
    }

    @Override
    public void onMessage(DecodedMessage message) {
        if (message.opcode() != opcode) return;

        for (Map.Entry<String, FieldValue> field : message.fields().entrySet()) {
            if (idPath.test(field.getKey()) && field.getValue().value() != null) ids.add(String.valueOf(field.getValue().value()));
        }
    }

    /** How many different track IDs were seen. */
    public int count() {
        return ids.size();
    }
}
