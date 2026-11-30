package com.pcapplayer.sensorTimeline;

import com.pcapplayer.autotag.archive.ArchiveService;
import com.pcapplayer.autotag.archive.InMemoryArchiveStore;
import com.pcapplayer.pcapProcessing.extract.ExtractionSettings;
import com.pcapplayer.pcapProcessing.extract.MessageExtractor;
import com.pcapplayer.pcapProcessing.script.EConnectionMode;
import com.pcapplayer.pcapProcessing.summary.CaptureScanner;
import com.pcapplayer.recordManagement.model.Category;
import com.pcapplayer.testSupport.CaptureFiles;
import com.pcapplayer.testSupport.Frames;
import com.pcapplayer.testSupport.SampleIcdMessages;
import com.pcapplayer.testSupport.TestCatalog;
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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The archive's sensors timeline by message type: paz-opr01 holds one file with two sensors, 5100 (a status message a
 * second for 10 s, a track report in seconds 5-9) and 5200 (no category chosen), decoded with the sample ICD.
 */
class ArchiveMessageTimelineTest {

    /** 2023-11-14 22:13:20 UTC, the time in the file's name. */
    private static final long START_NANOS = 1_700_000_000_000_000_000L;
    private static final long START_US = START_NANOS / 1000;
    private static final long SECOND_US = 1_000_000;

    @TempDir
    Path dir;

    private TestCatalog test;
    private InMemoryArchiveStore store;
    private ArchiveTimelineService service;

    @BeforeEach
    void setUp() throws IOException {
        CaptureFiles.assumeLibpcap(dir);
        test = new TestCatalog(dir, SampleIcdMessages.icd());
        Category radar = test.catalog.icds().setCategoryIcd(test.catalog.taxonomy().createCategory("Radar", EConnectionMode.UDP_SERVER).id(),
                "sample-v1");
        test.catalog.taxonomy().mapSensors(Map.of("paz-opr01:5100", radar.id()));
        store = new InMemoryArchiveStore().put("paz-opr01/2023-11-14_22-13-20.pcap", capture(), 1);
        ArchiveService archive = new ArchiveService(store, 500, "yyyy-MM-dd_HH-mm-ss", "UTC");
        service = new ArchiveTimelineService(archive, new CaptureScanner(ExtractionSettings.defaults()),
                new MessageExtractor(ExtractionSettings.defaults()), test.catalog.records(), test.catalog.events(), test.catalog.taxonomy(),
                test.uploads, test.catalog.icds(),
                new ArchiveTimelineService.Settings("paz-opr", 500, TimeUnit.MINUTES.toMicros(60), dir.resolve("work")));
    }

    @Test
    void aLinePerMessageTypeOfEachSensorWithAnIcd() {
        ArchiveTimelineService.MessageTimeline result = service.messages(request(null));

        assertEquals(1, result.decoded());
        assertEquals(1, result.withoutIcd(), "5200 has no category yet");
        assertEquals(2, result.lines().size());
        ArchiveTimelineService.MessageLine status = result.lines().get(0);
        assertEquals("paz-opr01:5100", status.sensor());
        assertEquals("Radar", status.categoryName());
        assertEquals("sample-v1", status.icdId());
        assertEquals(10, status.messages());
        assertArrayEquals(new long[]{1, 1, 1, 1, 1, 1, 1, 1, 1, 1}, status.counts());
        assertArrayEquals(new long[]{0, 0, 0, 0, 0, 1, 1, 1, 1, 1}, result.lines().get(1).counts());
    }

    @Test
    void eachFileIsDecodedOnceAndAnyRangeIsDrawnFromIt() {
        service.messages(request(null));
        int opened = store.opened.get();

        ArchiveTimelineService.MessageTimeline zoomed = service.messages(
                new ArchiveTimelineService.TimelineRequest(START_US + 5 * SECOND_US, START_US + 7 * SECOND_US - 1, 2, null));

        assertEquals(opened, store.opened.get(), "nothing downloaded again");
        assertArrayEquals(new long[]{1, 1}, zoomed.lines().get(0).counts());
        assertArrayEquals(new long[]{1, 1}, zoomed.lines().get(1).counts());
    }

    @Test
    void theIcdFilterKeepsItsSensors() {
        assertEquals(List.of(), service.messages(request("other-icd")).lines());
        assertEquals(2, service.messages(request("sample-v1")).lines().size());
    }

    private static ArchiveTimelineService.TimelineRequest request(String icdId) {
        return new ArchiveTimelineService.TimelineRequest(START_US, START_US + 10 * SECOND_US - 1, 10, icdId);
    }

    private byte[] capture() throws IOException {
        List<CaptureFiles.Frame> frames = new ArrayList<>();

        for (int i = 0; i < 10; i++) {
            long ts = START_NANOS + i * 1_000_000_000L;
            frames.add(frame(ts, 5100, SampleIcdMessages.status(i, 0, 0)));
            frames.add(frame(ts + 2000, 5200, SampleIcdMessages.status(i, 0, 0)));
            if (i < 5) continue;
            frames.add(frame(ts + 1000, 5100, SampleIcdMessages.track(i, 0, 0, 0, 0,
                    new SampleIcdMessages.TargetValues(i, 32f, 34f, (short) 100, 0, (byte) 1))));
        }
        frames.sort((a, b) -> Long.compare(a.tsNanos(), b.tsNanos()));
        Path file = Files.createTempFile(dir, "capture", ".pcap");
        CaptureFiles.writePcap(file, CaptureFiles.LINKTYPE_ETHERNET, frames);
        byte[] bytes = Files.readAllBytes(file);
        Files.delete(file);
        return bytes;
    }

    private static CaptureFiles.Frame frame(long tsNanos, int port, byte[] message) {
        return new CaptureFiles.Frame(tsNanos, Frames.ethernet(Frames.ipv4("10.0.0.1", "10.0.0.2", Frames.PROTO_UDP, Frames.udp(40000, port, message))));
    }
}
