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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The sensors timeline by message type, over a real capture: 10 s on one port, a status message every second and a
 * track report in seconds 5-9, decoded with the sample ICD.
 */
class SensorMessageTimelineTest {

    private static final long CAPTURE_US = 1_700_000_000_000_000L;
    private static final long SECOND_US = 1_000_000L;
    private static final int PORT = 5100;

    @TempDir
    Path dir;

    private TestCatalog test;
    private SensorTimelineService timeline;
    private Category radar;
    private Category plain;

    @BeforeEach
    void setUp() throws IOException {
        CaptureFiles.assumeLibpcap(dir);
        test = new TestCatalog(dir, SampleIcdMessages.icd());
        timeline = test.catalog.sensorTimeline();
        radar = test.catalog.icds().setCategoryIcd(test.catalog.taxonomy().createCategory("Radar", EConnectionMode.UDP_SERVER).id(),
                "sample-v1");
        plain = test.catalog.taxonomy().createCategory("Plain", EConnectionMode.UDP_SERVER);
    }

    @Test
    void aLinePerMessageTypeOfEachSensor() throws IOException {
        record(radar, "radar.pcap");

        SensorTimelineService.MessageTimeline result = timeline.messages(request(null));

        assertEquals(1, result.decoded());
        assertEquals(2, result.lines().size());
        SensorTimelineService.MessageLine status = result.lines().get(0);
        assertEquals("Radar", status.categoryName());
        assertEquals(PORT, status.port());
        assertEquals("sample-v1", status.icdId());
        assertEquals(10, status.messages());
        assertArrayEquals(new long[]{1, 1, 1, 1, 1, 1, 1, 1, 1, 1}, status.counts());
        SensorTimelineService.MessageLine tracks = result.lines().get(1);
        assertEquals(5, tracks.messages());
        assertArrayEquals(new long[]{0, 0, 0, 0, 0, 1, 1, 1, 1, 1}, tracks.counts());
    }

    @Test
    void theIcdFilterKeepsItsRecordingsAndRecordingsWithoutAnIcdAreCounted() throws IOException {
        record(radar, "radar.pcap");
        record(plain, "plain.pcap");

        SensorTimelineService.MessageTimeline all = timeline.messages(request(null));
        assertEquals(1, all.withoutIcd(), "the Plain recording has no ICD");
        assertEquals(2, all.lines().size());
        assertEquals(List.of(), timeline.messages(request("other-icd")).lines());
        assertEquals(1, timeline.timeline(request("sample-v1")).records(), "the packets timeline takes the filter too");
        assertEquals(2, timeline.timeline(request(null)).records());
    }

    @Test
    void aBadRangeIsRefused() {
        assertEquals("INVALID_RANGE", assertThrows(ApiException.class,
                () -> timeline.messages(new SensorTimelineService.TimelineRequest(CAPTURE_US, CAPTURE_US, 10, null))).code());
    }

    private static SensorTimelineService.TimelineRequest request(String icdId) {
        return new SensorTimelineService.TimelineRequest(CAPTURE_US, CAPTURE_US + 10 * SECOND_US - 1, 10, icdId);
    }

    private Record record(Category category, String name) throws IOException {
        List<Frame> frames = new ArrayList<>();

        for (int i = 0; i < 10; i++) {
            long atNanos = TimeUnit.MICROSECONDS.toNanos(CAPTURE_US + i * SECOND_US);
            frames.add(frame(atNanos, SampleIcdMessages.status(i, 0, 0)));
            if (i < 5) continue;
            frames.add(frame(atNanos + 1000, SampleIcdMessages.track(i, 0, 0, 0, 0,
                    new SampleIcdMessages.TargetValues(i, 32f, 34f, (short) 100, 0, (byte) 1))));
        }
        Path pcap = CaptureFiles.writePcap(dir.resolve(name), CaptureFiles.LINKTYPE_ETHERNET, frames);
        Path temp = test.uploads.newTempPath();
        Files.copy(pcap, temp);
        UploadService.Upload upload = test.uploads.register(temp, name, "test");
        return test.catalog.records().create(new RecordService.CreateRequest(upload.id(), null, name, "", category.id(),
                List.of(), List.of(PORT), null, CAPTURE_US, CAPTURE_US + 9 * SECOND_US + 1000, "test", "NEW_NAME", null));
    }

    private static Frame frame(long atNanos, byte[] message) {
        return new Frame(atNanos, Frames.ethernet(Frames.ipv4("10.0.0.30", "10.0.0.10", Frames.PROTO_UDP, Frames.udp(40_000, PORT, message))));
    }
}
