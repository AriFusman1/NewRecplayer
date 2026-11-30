package com.pcapplayer.recordManagement.service;

import com.pcapplayer.errorHandling.ApiException;
import com.pcapplayer.pcapProcessing.script.EConnectionMode;
import com.pcapplayer.recordManagement.model.Category;
import com.pcapplayer.recordManagement.model.Event;
import com.pcapplayer.recordManagement.model.Record;
import com.pcapplayer.recordManagement.model.RelevanceStats;
import com.pcapplayer.testSupport.CaptureFiles;
import com.pcapplayer.testSupport.CaptureFiles.Frame;
import com.pcapplayer.testSupport.Frames;
import com.pcapplayer.testSupport.SampleIcdMessages;
import com.pcapplayer.testSupport.TestCatalog;
import com.pcapplayer.uploadHandling.UploadService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Event suggestions over real captures: records with relevant data at the same time are suggested together, the
 * parts are stored with each record and found again only when what they depend on changed, and saved events are
 * left out.
 */
class EventSuggestionServiceTest {

    private static final long CAPTURE_US = 1_700_000_000_000_000L;
    private static final long SECOND_US = 1_000_000L;
    private static final int PORT = 5100;
    private static final long STATUS = 1;
    private static final long TRACK = 2;

    @TempDir
    Path dir;

    private TestCatalog test;
    private EventSuggestionService suggestions;
    private Category radar;
    private Category sonar;

    @BeforeEach
    void setUp() throws IOException {
        CaptureFiles.assumeLibpcap(dir);
        test = new TestCatalog(dir, SampleIcdMessages.icd()); // "sample-v1": Status 0x0001 (the keep-alive here), Track 0x0002
        suggestions = test.catalog.suggestions();
        radar = withIcd("Radar");
        sonar = withIcd("Sonar");
        keepAlive(List.of(STATUS));
    }

    private Category withIcd(String name) {
        return test.catalog.icds().setCategoryIcd(test.catalog.taxonomy().createCategory(name, EConnectionMode.UDP_SERVER).id(), "sample-v1");
    }

    private void keepAlive(List<Long> opcodes) {
        test.catalog.icds().saveSettings("sample-v1", new IcdService.SettingsRequest(null, null, opcodes, null, null));
    }

    private EventSuggestionService.Suggestions suggest() {
        return suggestions.suggest(new EventSuggestionService.SuggestRequest(null, null, null, null, null));
    }

    @Test
    void recordsWithRelevantDataTogetherAreSuggested() throws IOException {
        Record north = record("north", radar, 0, true, 1);
        Record south = record("south", sonar, 3, true, 2);
        record("quiet", radar, 0, false, 3);
        record("alone", radar, 500, true, 4);

        EventSuggestionService.Suggestions result = suggest();

        assertEquals(1, result.suggestions().size(), "\"quiet\" has only keep-alives and \"alone\" has nobody with it");
        EventSuggestionService.Suggestion suggestion = result.suggestions().get(0);
        assertEquals(List.of("north", "south"), suggestion.records().stream().map(EventSuggestionService.SuggestedRecord::recordName).toList());
        assertTrue(suggestion.fromUs() >= north.startUs() - 5 * SECOND_US && suggestion.fromUs() <= south.startUs(), "starts when south joins");
        assertTrue(suggestion.toUs() <= north.endUs() && suggestion.toUs() > south.startUs());
        assertTrue(suggestion.records().stream().allMatch(row -> row.relevantCount() > 0));
        assertEquals(4, result.recordsChecked());
        assertEquals(0, result.withoutIcd());
    }

    @Test
    void thePartsAreStoredWithTheRecordAndReused() throws IOException {
        Record north = record("north", radar, 0, true, 1);
        record("south", sonar, 0, true, 2);

        suggest();

        RelevanceStats stored = test.repo.record(north.id()).relevance();
        assertNotNull(stored);
        assertEquals("sample-v1", stored.icdId());
        assertEquals(List.of(STATUS), stored.keepAliveOpcodes());
        assertEquals(1, stored.parts().size(), "a track every second, closer than the 30 s gap");
        assertEquals(north.updatedAtMs(), test.repo.record(north.id()).updatedAtMs(), "finding parts is not an edit");

        suggest();
        assertEquals(stored.computedAtMs(), test.repo.record(north.id()).relevance().computedAtMs(), "nothing changed: reused");
        assertEquals(stored, new TestCatalog(dir, SampleIcdMessages.icd()).repo.record(north.id()).relevance(), "survives a restart");
    }

    @Test
    void newKeepAliveTypesOrSplitSettingsFindThePartsAgain() throws IOException {
        Record north = record("north", radar, 0, true, 1);
        record("south", sonar, 0, true, 2);
        suggest();

        keepAlive(List.of(STATUS, TRACK));
        EventSuggestionService.Suggestions result = suggest();

        assertTrue(result.suggestions().isEmpty(), "everything is a keep-alive now");
        assertEquals(List.of(STATUS, TRACK), test.repo.record(north.id()).relevance().keepAliveOpcodes());
        assertTrue(test.repo.record(north.id()).relevance().parts().isEmpty());

        keepAlive(List.of(STATUS));
        suggestions.suggest(new EventSuggestionService.SuggestRequest(null, 1.0, 0.0, null, null));
        RelevanceStats split = test.repo.record(north.id()).relevance();
        assertEquals(1_000_000_000L, split.gapNanos());
        assertEquals(0, split.marginNanos());
    }

    @Test
    void aSavedEventWithTheseRecordsIsLeftOut() throws IOException {
        Record north = record("north", radar, 0, true, 1);
        Record south = record("south", sonar, 0, true, 2);
        assertEquals(1, suggest().suggestions().size());

        test.catalog.events().create(new EventService.CreateRequest("Launch", "", north.startUs(), north.endUs(),
                List.of(north.id()), Map.of(), "test"));
        assertEquals(1, suggest().suggestions().size(), "the event lacks south");

        test.catalog.events().create(new EventService.CreateRequest("Launch 2", "", north.startUs(), north.endUs(),
                List.of(north.id(), south.id()), Map.of(), "test"));
        assertTrue(suggest().suggestions().isEmpty());
    }

    @Test
    void theThresholdTheRangeAndRecordsWithoutIcd() throws IOException {
        record("north", radar, 0, true, 1);
        record("south", sonar, 0, true, 2);
        record("unknown", test.catalog.taxonomy().createCategory("Unknown", EConnectionMode.UDP_SERVER), 0, true, 3);

        assertTrue(suggestions.suggest(new EventSuggestionService.SuggestRequest(3, null, null, null, null)).suggestions().isEmpty(),
                "the record without an ICD does not count");
        assertEquals(1, suggest().withoutIcd());
        assertTrue(suggestions.suggest(new EventSuggestionService.SuggestRequest(null, null, null, CAPTURE_US + 3600 * SECOND_US, null))
                .suggestions().isEmpty(), "no record after the range start");
        assertEquals("INVALID_MIN_RECORDS", assertThrows(ApiException.class,
                () -> suggestions.suggest(new EventSuggestionService.SuggestRequest(1, null, null, null, null))).code());
    }

    @Test
    void alreadySavedNeedsOverlapAndEveryRecord() {
        EventWindows.Window window = new EventWindows.Window(100, 200, Set.of("a", "b"));

        assertTrue(EventSuggestionService.alreadySaved(window, List.of(event(150, 300, "a", "b", "c"))));
        assertFalse(EventSuggestionService.alreadySaved(window, List.of(event(300, 400, "a", "b"))), "another time");
        assertFalse(EventSuggestionService.alreadySaved(window, List.of(event(0, 400, "a"))), "lacks b");
    }

    private static Event event(long fromUs, long toUs, String... recordIds) {
        return new Event("e", "e", "", fromUs, toUs, List.of(recordIds), "t", 0, 0, Map.of());
    }

    /**
     * A record of a 20-datagram capture, one every half second: status messages (keep-alives), and with
     * {@code tracks} a track every second message.
     *
     * @param offsetSeconds when the capture starts, after {@link #CAPTURE_US}
     * @param seed          makes the capture's bytes unique, so each record has its own file
     */
    private Record record(String name, Category category, int offsetSeconds, boolean tracks, int seed) throws IOException {
        long startUs = CAPTURE_US + offsetSeconds * SECOND_US;
        List<Frame> frames = new ArrayList<>();

        for (int i = 0; i < 20; i++) {
            byte[] message = tracks && i % 2 == 1
                    ? SampleIcdMessages.track(i, 0, 0, 0, 0, new SampleIcdMessages.TargetValues(seed, 32f, 34f, (short) 100, 0, (byte) 1))
                    : SampleIcdMessages.status(i, seed, 0);
            byte[] udp = Frames.udp(40_000, PORT, message);
            frames.add(new Frame(TimeUnit.MICROSECONDS.toNanos(startUs + i * SECOND_US / 2),
                    Frames.ethernet(Frames.ipv4("10.0.0.30", "10.0.0.10", Frames.PROTO_UDP, udp))));
        }
        Path pcap = CaptureFiles.writePcap(dir.resolve(name + ".pcap"), CaptureFiles.LINKTYPE_ETHERNET, frames);
        Path temp = test.uploads.newTempPath();
        Files.copy(pcap, temp);
        UploadService.Upload upload = test.uploads.register(temp, name + ".pcap", "test");
        long endUs = startUs + 19 * SECOND_US / 2;
        return test.catalog.records().create(new RecordService.CreateRequest(upload.id(), null, name, "", category.id(),
                List.of(), List.of(PORT), null, startUs, endUs, "test", "NEW_NAME", null));
    }
}
