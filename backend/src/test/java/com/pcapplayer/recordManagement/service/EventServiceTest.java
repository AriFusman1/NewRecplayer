package com.pcapplayer.recordManagement.service;

import com.pcapplayer.errorHandling.ApiException;
import com.pcapplayer.pcapProcessing.script.EConnectionMode;
import com.pcapplayer.recordManagement.model.Category;
import com.pcapplayer.recordManagement.model.Event;
import com.pcapplayer.recordManagement.model.EventTarget;
import com.pcapplayer.recordManagement.model.Record;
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
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Event search over real captures (written here, read with libpcap): records overlapping the range, judged
 * with their ICD's keep-alive types, an ICD detected for a record without one, and saving the event.
 */
class EventServiceTest {

    private static final long CAPTURE_US = 1_700_000_000_000_000L;
    private static final long SECOND_US = 1_000_000L;
    private static final int PORT = 5100;
    private static final long STATUS = 1;

    @TempDir
    Path dir;

    private TestCatalog test;
    private EventService events;
    private Category radar;

    @BeforeEach
    void setUp() throws IOException {
        test = new TestCatalog(dir, SampleIcdMessages.icd()); // "sample-v1": Status 0x0001 (the keep-alive here), Track 0x0002
        events = test.catalog.events();
        radar = test.catalog.icds().setCategoryIcd(test.catalog.taxonomy().createCategory("Radar", EConnectionMode.UDP_SERVER).id(),
                "sample-v1");
        test.catalog.icds().saveSettings("sample-v1", new IcdService.SettingsRequest(null, null, List.of(STATUS), null, null));
    }

    @Test
    void searchJudgesEveryOverlappingRecord() throws IOException {
        Record busy = record("busy", radar, 0, true);
        Record quiet = record("quiet", radar, 0, false);
        Record later = record("later", radar, 100, true);
        Category noIcd = test.catalog.taxonomy().createCategory("Unknown", EConnectionMode.UDP_SERVER);
        Record unknown = record("unknown", noIcd, 0, true);

        EventService.SearchResult result = events.search(new EventService.SearchRequest(CAPTURE_US, CAPTURE_US + 5 * SECOND_US));

        assertEquals(List.of("busy", "unknown", "quiet"), result.rows().stream().map(EventService.SearchRow::recordName).toList(),
                "relevant first; \"later\" does not overlap");
        EventService.SearchRow busyRow = result.rows().get(0);
        assertEquals(ERelevance.RELEVANT, busyRow.relevance());
        assertEquals("sample-v1", busyRow.icdId());
        assertFalse(busyRow.icdDetected());
        assertTrue(busyRow.relevantCount() > 0);
        assertTrue(busyRow.firstRelevantUs() >= CAPTURE_US);

        EventService.SearchRow unknownRow = result.rows().get(1);
        assertEquals(ERelevance.RELEVANT, unknownRow.relevance());
        assertTrue(unknownRow.icdDetected(), "its category has no ICD: detected");
        assertEquals("sample-v1", unknownRow.icdId());

        EventService.SearchRow quietRow = result.rows().get(2);
        assertEquals(ERelevance.ONLY_KEEPALIVE, quietRow.relevance());
        assertEquals(0, quietRow.relevantCount());
        assertNull(quietRow.firstRelevantUs());
        assertFalse(result.truncated());
        assertTrue(later.startUs() > CAPTURE_US + 5 * SECOND_US);
        assertEquals(unknown.id(), unknownRow.recordId());
        assertEquals(quiet.id(), quietRow.recordId());
        assertEquals(busy.id(), busyRow.recordId());
    }

    @Test
    void savingKeepsTheRecordsAndTheProposedIcds() throws IOException {
        Record busy = record("busy", radar, 0, true);
        Category noIcd = test.catalog.taxonomy().createCategory("Unknown", EConnectionMode.UDP_SERVER);
        Record unknown = record("unknown", noIcd, 0, true);

        Event event = events.create(new EventService.CreateRequest(" Rocket ", "", CAPTURE_US, CAPTURE_US + 5 * SECOND_US,
                List.of(busy.id(), unknown.id(), busy.id(), "deleted"), Map.of(unknown.id(), "sample-v1"), "tester"));

        assertEquals("Rocket", event.name());
        assertEquals(List.of(busy.id(), unknown.id()), event.recordIds());
        assertEquals("sample-v1", test.repo.record(unknown.id()).icdId(), "the proposed ICD was saved");
        assertNull(test.repo.record(busy.id()).icdId(), "its category's ICD is enough");
        assertEquals(List.of(event), test.catalog.catalog().events());
        assertEquals("EVENT_NAME_TAKEN", assertThrows(ApiException.class, () -> events.create(new EventService.CreateRequest(
                "rocket", "", CAPTURE_US, CAPTURE_US, List.of(busy.id()), null, "tester"))).code());

        test.catalog.records().delete(busy.id());
        assertEquals(List.of(unknown.id()), test.repo.event(event.id()).recordIds(), "a deleted record leaves its events");

        Event played = events.saveTargets(event.id(), Map.of(unknown.id(), new EventTarget(" 10.0.0.9 ", 6000), "stranger", new EventTarget("x", 1),
                busy.id(), new EventTarget("10.0.0.8", 0)));
        assertEquals(Map.of(unknown.id(), new EventTarget("10.0.0.9", 6000)), played.targets(), "only records of the event, valid ports");

        Event renamed = events.update(event.id(), new EventService.UpdateRequest("Rocket 2", null, null));
        assertEquals(played.targets(), renamed.targets(), "kept by an edit");
        assertEquals("Rocket 2", renamed.name());
        assertEquals(List.of(unknown.id()), renamed.recordIds());
        events.delete(event.id());
        assertTrue(test.repo.events().isEmpty());
        assertEquals(404, assertThrows(ApiException.class, () -> events.delete(event.id())).status());
    }

    @Test
    void tracksAreCountedPerRecord() throws IOException {
        Record busy = record("busy", radar, 0, true);
        Record quiet = record("quiet", radar, 0, false);
        Record unknown = record("unknown", test.catalog.taxonomy().createCategory("Unknown", EConnectionMode.UDP_SERVER), 0, true);
        assertTrue(test.catalog.tracks().counts().isEmpty(), "no track field set yet");

        test.catalog.icds().saveSettings("sample-v1", new IcdService.SettingsRequest(null, null, List.of(STATUS), 2L, "targets[*].id"));
        Map<String, Integer> counts = test.catalog.tracks().counts();

        assertEquals(1, counts.get(busy.id()), "every track message reports target 1");
        assertEquals(0, counts.get(quiet.id()), "statuses only");
        assertFalse(counts.containsKey(unknown.id()), "no ICD: not counted");
        assertEquals(counts, test.catalog.tracks().counts(), "the second time from the stored counts");
        assertEquals(1, test.repo.record(busy.id()).trackStats().count(), "stored with the record");
        assertEquals(busy.updatedAtMs(), test.repo.record(busy.id()).updatedAtMs(), "counting is not an edit");
        assertEquals(1, new TestCatalog(dir, SampleIcdMessages.icd()).repo.record(busy.id()).trackStats().count(), "survives a restart");

        test.catalog.icds().saveSettings("sample-v1", new IcdService.SettingsRequest(null, null, List.of(STATUS), 2L, "targets[*].kind"));
        test.catalog.tracks().counts();
        assertEquals("targets[*].kind", test.repo.record(busy.id()).trackStats().path(), "counted again for the new field");
        assertEquals("ICD_SETTINGS_INVALID", assertThrows(ApiException.class, () -> test.catalog.icds().saveSettings("sample-v1",
                new IcdService.SettingsRequest(null, null, List.of(), 2L, "targets[*]"))).code(), "an array, not a value");
        assertEquals("ICD_SETTINGS_INVALID", assertThrows(ApiException.class, () -> test.catalog.icds().saveSettings("sample-v1",
                new IcdService.SettingsRequest(null, null, List.of(), 9L, "targets[*].id"))).code(), "no such message");
    }

    @Test
    void badRangesAreRefused() {
        assertEquals("INVALID_TIME_RANGE", assertThrows(ApiException.class,
                () -> events.search(new EventService.SearchRequest(CAPTURE_US + 1, CAPTURE_US))).code());
        assertEquals("TIME_REQUIRED", assertThrows(ApiException.class,
                () -> events.search(new EventService.SearchRequest(null, CAPTURE_US))).code());
    }

    /**
     * A record of 10 seconds of UDP datagrams to {@link #PORT}, one message every 500 ms: statuses, and with
     * {@code tracks} a track every second message.
     *
     * @param offsetSeconds when the capture starts, after {@link #CAPTURE_US}
     */
    private Record record(String name, Category category, int offsetSeconds, boolean tracks) throws IOException {
        long startUs = CAPTURE_US + offsetSeconds * SECOND_US;
        List<Frame> frames = new ArrayList<>();

        for (int i = 0; i < 20; i++) {
            byte[] message = tracks && i % 2 == 1
                    ? SampleIcdMessages.track(i, 0, 0, 0, 0, new SampleIcdMessages.TargetValues(1, 32f, 34f, (short) 100, 0, (byte) 1))
                    : SampleIcdMessages.status(i, 0, 0);
            byte[] udp = Frames.udp(40_000, PORT, message);
            frames.add(new Frame(TimeUnit.MICROSECONDS.toNanos(startUs + i * SECOND_US / 2),
                    Frames.ethernet(Frames.ipv4("10.0.0.30", "10.0.0.10", Frames.PROTO_UDP, udp))));
        }
        Path pcap = CaptureFiles.writePcap(dir.resolve(name + ".pcap"), CaptureFiles.LINKTYPE_ETHERNET, frames);
        Path temp = test.uploads.newTempPath();
        Files.copy(pcap, temp);
        UploadService.Upload upload = test.uploads.register(temp, name + ".pcap", "test");
        long endUs = startUs + 19 * SECOND_US / 2; // the last datagram
        return test.catalog.records().create(new RecordService.CreateRequest(upload.id(), null, name, "", category.id(),
                List.of(), List.of(PORT), null, startUs, endUs, "test", "NEW_NAME", null)); // identical captures share one file
    }
}
