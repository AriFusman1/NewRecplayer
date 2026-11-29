package com.pcapplayer.recordManagement.service;

import com.pcapplayer.errorHandling.ApiException;
import com.pcapplayer.pcapProcessing.script.EConnectionMode;
import com.pcapplayer.recordManagement.model.Category;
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
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Tracks over time in a real capture: 60 s, one track report a second; track IDs 1-2 in the first half, and 10-19 (a
 * new one every 3 s) in the second.
 */
class TrackTimelineServiceTest {

    private static final long CAPTURE_US = 1_700_000_000_000_000L;
    private static final long SECOND_US = 1_000_000L;
    private static final int PORT = 5100;

    @TempDir
    Path dir;

    private TestCatalog test;
    private TrackTimelineService timeline;
    private Category radar;

    @BeforeEach
    void setUp() throws IOException {
        CaptureFiles.assumeLibpcap(dir);
        test = new TestCatalog(dir, SampleIcdMessages.icd());
        timeline = test.catalog.trackTimeline();
        radar = test.catalog.icds().setCategoryIcd(test.catalog.taxonomy().createCategory("Radar", EConnectionMode.UDP_SERVER).id(),
                "sample-v1");
        test.catalog.icds().saveSettings("sample-v1", new IcdService.SettingsRequest(null, null, List.of(1L), 2L, "targets[*].id"));
    }

    @Test
    void tracksPerBin() throws IOException {
        Record record = record();

        TrackTimelineService.Timeline result = timeline.timeline(record.id(), 2);

        assertEquals("sample-v1", result.icdId());
        assertEquals(12, result.totalTracks());
        assertEquals(2, result.bins().size());
        assertEquals(2, result.bins().get(0).tracks(), "IDs 1 and 2");
        assertEquals(10, result.bins().get(1).tracks(), "IDs 10-19");
        assertEquals(record.startUs(), result.bins().get(0).startUs());
        assertEquals(record.endUs(), result.bins().get(1).endUs());
        assertEquals(60, result.bins().get(0).reports() + result.bins().get(1).reports());
    }

    @Test
    void theBusiestWindowHasTheMostDistinctIds() throws IOException {
        Record record = record();

        TrackTimelineService.Busiest busiest = timeline.busiest(record.id(), 0.25);

        assertEquals(15 * SECOND_US, busiest.endUs() - busiest.startUs());
        assertEquals(7, busiest.tracks(), "27-42 s: IDs 1 and 2, then 10-14 (a new one every 3 s)");
        assertEquals(record.startUs() + 27 * SECOND_US, busiest.startUs(), "the earliest of equal windows (28-43 s has 7 too)");
        assertEquals(12, busiest.totalTracks());
    }

    @Test
    void wrongInputAndAnIcdWithoutTrackField() throws IOException {
        Record record = record();

        assertEquals("INVALID_BINS", assertThrows(ApiException.class, () -> timeline.timeline(record.id(), 0)).code());
        assertEquals("INVALID_WINDOW", assertThrows(ApiException.class, () -> timeline.busiest(record.id(), 0.0)).code());
        test.catalog.icds().saveSettings("sample-v1", new IcdService.SettingsRequest(null, null, List.of(1L), null, null));
        assertEquals("NO_TRACK_FIELD", assertThrows(ApiException.class, () -> timeline.timeline(record.id(), null)).code());
    }

    private Record record() throws IOException {
        List<Frame> frames = new ArrayList<>();

        for (int i = 0; i < 60; i++) {
            int id = i < 30 ? 1 + i % 2 : 10 + (i - 30) / 3;
            byte[] message = SampleIcdMessages.track(i, 0, 0, 0, 0, new SampleIcdMessages.TargetValues(id, 32f, 34f, (short) 100, 0, (byte) 1));
            frames.add(new Frame(TimeUnit.MICROSECONDS.toNanos(CAPTURE_US + i * SECOND_US),
                    Frames.ethernet(Frames.ipv4("10.0.0.30", "10.0.0.10", Frames.PROTO_UDP, Frames.udp(40_000, PORT, message)))));
        }
        Path pcap = CaptureFiles.writePcap(dir.resolve("tracks.pcap"), CaptureFiles.LINKTYPE_ETHERNET, frames);
        Path temp = test.uploads.newTempPath();
        Files.copy(pcap, temp);
        UploadService.Upload upload = test.uploads.register(temp, "tracks.pcap", "test");
        return test.catalog.records().create(new RecordService.CreateRequest(upload.id(), null, "tracks", "", radar.id(),
                List.of(), List.of(PORT), null, CAPTURE_US, CAPTURE_US + 59 * SECOND_US, "test", "NEW_NAME", null));
    }
}
