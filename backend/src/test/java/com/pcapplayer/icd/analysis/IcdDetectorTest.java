package com.pcapplayer.icd.analysis;

import com.pcapplayer.icd.decode.ScriptDecoder;
import com.pcapplayer.icd.loading.JsonIcdLoader;
import com.pcapplayer.icd.model.IcdDefinition;
import com.pcapplayer.pcapProcessing.script.EConnectionMode;
import com.pcapplayer.pcapProcessing.script.ReplayScript;
import com.pcapplayer.pcapProcessing.script.ScriptFlow;
import com.pcapplayer.pcapProcessing.script.ScriptStep;
import com.pcapplayer.testSupport.SampleIcdMessages;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Choosing the ICD that explains a recording, and telling relevant messages from keep-alives. */
class IcdDetectorTest {

    private static final long MS = 1_000_000;
    private static final long STATUS = 1;
    private static final long TRACK = 2;

    /** Reads the header at the wrong place for the sample messages: every length it finds is impossible. */
    private static final String OTHER_ICD = """
            {"id": "other-v1", "name": "Other", "byteOrder": "LITTLE_ENDIAN",
             "header": {"lengthIncludesHeader": true, "fields": [
               {"name": "length", "type": "UINT32", "role": "length"},
               {"name": "type", "type": "UINT32", "role": "opcode"}]},
             "messages": [{"opcode": 1, "name": "Ping", "fields": [{"name": "value", "type": "UINT8"}]}]}""";

    private final IcdDefinition sample = SampleIcdMessages.icd();

    @Test
    void theIcdThatDecodesTheBytesWins() throws Exception {
        IcdDefinition other = JsonIcdLoader.load(OTHER_ICD.getBytes(StandardCharsets.UTF_8));
        ReplayScript script = script(statuses(5));

        IcdDetector.Detection detection = IcdDetector.detect(script, 0, List.of(other, sample));

        assertEquals("sample-v1", detection.best().icdId());
        assertEquals(1.0, detection.best().score(), 1e-9);
        assertEquals(5, detection.best().messages());
        assertEquals(List.of("sample-v1", "other-v1"), detection.candidates().stream().map(IcdDetector.Candidate::icdId).toList());
        assertTrue(detection.candidates().get(1).score() < IcdDetector.MIN_SCORE);
    }

    @Test
    void nothingIsChosenWhenNoIcdFits() throws Exception {
        IcdDefinition other = JsonIcdLoader.load(OTHER_ICD.getBytes(StandardCharsets.UTF_8));

        assertNull(IcdDetector.detect(script(statuses(5)), 0, List.of(other)).best());
        assertNull(IcdDetector.detect(script(statuses(2)), 0, List.of(sample)).best(), "too few messages to decide");
    }

    @Test
    void onlyKeepAlivesAreNotRelevant() {
        RelevanceAnalyzer quiet = new RelevanceAnalyzer(Set.of(STATUS));
        ScriptDecoder.decode(script(statuses(4)), 0, sample, quiet);

        assertFalse(quiet.relevant());
        assertEquals(4, quiet.keepAliveCount());
        assertEquals(List.of(new RelevanceAnalyzer.TypeCount(STATUS, "Status", 4, true)), quiet.counts());
    }

    @Test
    void anyOtherMessageIsRelevant() {
        List<byte[]> messages = new ArrayList<>(statuses(3));
        messages.add(1, track(1));
        messages.add(track(2));
        RelevanceAnalyzer busy = new RelevanceAnalyzer(Set.of(STATUS));

        ScriptDecoder.decode(script(messages), 0, sample, busy);

        assertTrue(busy.relevant());
        assertEquals(2, busy.relevantCount());
        assertEquals(3, busy.keepAliveCount());
        assertEquals(MS, busy.firstRelevantNanos(), "the second step");
        assertEquals(4 * MS, busy.lastRelevantNanos(), "the last step");
        assertEquals(List.of(STATUS, TRACK), busy.counts().stream().map(RelevanceAnalyzer.TypeCount::opcode).toList());
    }

    @Test
    void tracksAreTheDistinctIdsOfEveryElement() {
        List<byte[]> messages = new ArrayList<>(statuses(2));
        messages.add(SampleIcdMessages.track(1, 0, 0, 0, 0, target(1), target(2)));
        messages.add(SampleIcdMessages.track(2, 0, 0, 0, 0, target(2), target(3)));
        messages.add(SampleIcdMessages.track(3, 0, 0, 0, 0, target(3)));
        TrackCountAnalyzer tracks = new TrackCountAnalyzer(TRACK, path -> path.startsWith("targets[") && path.endsWith("].id"));

        ScriptDecoder.decode(script(messages), 0, sample, tracks);

        assertEquals(3, tracks.count(), "ids 1, 2 and 3; repeats and statuses do not count");
    }

    private static SampleIcdMessages.TargetValues target(int id) {
        return new SampleIcdMessages.TargetValues(id, 32f, 34f, (short) 100, 0, (byte) 1);
    }

    private static List<byte[]> statuses(int count) {
        List<byte[]> messages = new ArrayList<>();
        for (int i = 0; i < count; i++) messages.add(SampleIcdMessages.status(i, 0, 0));
        return messages;
    }

    private static byte[] track(int sequence) {
        return SampleIcdMessages.track(sequence, 0, 0, 0, 0,
                new SampleIcdMessages.TargetValues(1, 32f, 34f, (short) 100, 0, (byte) 1));
    }

    /** One message per step, 1 ms apart, on one flow. */
    private static ReplayScript script(List<byte[]> messages) {
        List<ScriptStep> steps = new ArrayList<>();
        long bytes = 0;

        for (byte[] message : messages) {
            steps.add(new ScriptStep.Send(steps.size() * MS, message, 0));
            bytes += message.length;
        }
        List<ScriptFlow> flows = List.of(new ScriptFlow(0, true, 1, 1000, 2, 2000));
        return new ReplayScript(EConnectionMode.UDP_SERVER, steps, steps.size(), bytes, steps.size() * MS, flows);
    }
}
