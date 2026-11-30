package com.pcapplayer.sensorTimeline;

import com.pcapplayer.autotag.archive.ArchiveService;
import com.pcapplayer.autotag.archive.InMemoryArchiveStore;
import com.pcapplayer.errorHandling.ApiException;
import com.pcapplayer.pcapProcessing.extract.ExtractionSettings;
import com.pcapplayer.pcapProcessing.extract.MessageExtractor;
import com.pcapplayer.pcapProcessing.script.EConnectionMode;
import com.pcapplayer.pcapProcessing.summary.CaptureScanner;
import com.pcapplayer.recordManagement.model.Category;
import com.pcapplayer.recordManagement.model.Event;
import com.pcapplayer.recordManagement.model.Record;
import com.pcapplayer.testSupport.CaptureFiles;
import com.pcapplayer.testSupport.Frames;
import com.pcapplayer.testSupport.TestCatalog;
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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The archive's sensors timeline: servers paz-opr*, a line per server and port, and cutting a window into an event. */
class ArchiveTimelineServiceTest {

    /** 2023-11-14 22:13:20 UTC, the time in the files' names. */
    private static final long START_NANOS = 1_700_000_000_000_000_000L;
    private static final long START_US = START_NANOS / 1000;
    private static final long SECOND_US = 1_000_000;

    @TempDir
    Path dir;

    private TestCatalog test;
    private InMemoryArchiveStore store;
    private Category radar;

    @BeforeEach
    void setUp() throws IOException {
        CaptureFiles.assumeLibpcap(dir);
        test = new TestCatalog(dir);
        radar = test.catalog.taxonomy().createCategory("Radar", EConnectionMode.UDP_SERVER);
        store = new InMemoryArchiveStore();
        // paz-opr01: sensors on 5000 (10 datagrams, 0-9 s) and 5001 (4 datagrams, 2-5 s); paz-opr02: 6000 (3 datagrams)
        store.put("paz-opr01/2023-11-14_22-13-20.pcap", udpCapture(new int[]{5000, 5001}, new int[]{10, 4}, new int[]{0, 2}), 1)
                .put("paz-opr02/day/2023-11-14_22-13-20.pcap", udpCapture(new int[]{6000}, new int[]{3}, new int[]{0}), 1)
                .put("other/2023-11-14_22-13-20.pcap", udpCapture(new int[]{7000}, new int[]{3}, new int[]{0}), 1)
                .put("paz-opr01/2023-11-14_22-13-20.txt", "not a capture".getBytes(), 1);
    }

    private ArchiveTimelineService service(int maxFiles) {
        ArchiveService archive = new ArchiveService(store, 500, "yyyy-MM-dd_HH-mm-ss", "UTC");
        return new ArchiveTimelineService(archive, new CaptureScanner(ExtractionSettings.defaults()),
                new MessageExtractor(ExtractionSettings.defaults()), test.catalog.records(), test.catalog.events(), test.catalog.taxonomy(),
                test.uploads, test.catalog.icds(),
                new ArchiveTimelineService.Settings("paz-opr", maxFiles, TimeUnit.MINUTES.toMicros(60), dir.resolve("work")));
    }

    /** One datagram per second to each port, from 10.0.0.1:40000 to 10.0.0.2:port, starting at its offset (seconds). */
    private byte[] udpCapture(int[] ports, int[] counts, int[] offsets) throws IOException {
        List<CaptureFiles.Frame> frames = new ArrayList<>();

        for (int p = 0; p < ports.length; p++) {
            for (int i = 0; i < counts[p]; i++) {
                long ts = START_NANOS + (offsets[p] + i) * 1_000_000_000L + p * 1000L;
                byte[] udp = Frames.udp(40000, ports[p], new byte[]{1, 2, 3, (byte) i});
                frames.add(new CaptureFiles.Frame(ts, Frames.ethernet(Frames.ipv4("10.0.0.1", "10.0.0.2", Frames.PROTO_UDP, udp))));
            }
        }
        frames.sort((a, b) -> Long.compare(a.tsNanos(), b.tsNanos()));
        Path file = Files.createTempFile(dir, "capture", ".pcap");
        CaptureFiles.writePcap(file, CaptureFiles.LINKTYPE_ETHERNET, frames);
        byte[] bytes = Files.readAllBytes(file);
        Files.delete(file);
        return bytes;
    }

    private ArchiveTimelineService.Timeline timeline(ArchiveTimelineService service) {
        return service.timeline(new ArchiveTimelineService.TimelineRequest(START_US, START_US + 10 * SECOND_US - 1, 10));
    }

    @Test
    void everySensorOfThePazServersIsALine() {
        ArchiveTimelineService.Timeline result = timeline(service(500));

        assertEquals(List.of("paz-opr01", "paz-opr02"), result.servers(), "folders not starting with paz-opr are left out");
        assertEquals(List.of("paz-opr01:5000", "paz-opr01:5001", "paz-opr02:6000"),
                result.lines().stream().map(ArchiveTimelineService.Line::sensor).toList(), "the client port 40000 is not a sensor");
        assertEquals(List.of(10L, 4L, 3L), result.lines().stream().map(ArchiveTimelineService.Line::packets).toList());
        assertEquals(0, result.lines().get(1).counts()[0], "port 5001 starts at 2 s");
        assertEquals(0, result.lines().get(1).counts()[8]);
        assertEquals(3, result.files());
        assertEquals(1, result.unreadable(), "the text file");
        assertNull(result.lines().get(0).categoryId(), "no category chosen yet");
    }

    @Test
    void cuttingAWindowStoresTheFilesAndRemembersTheSensorsCategories() {
        ArchiveTimelineService service = service(500);

        Event event = service.cut(new ArchiveTimelineService.CutRequest("Salvo", "two sensors", START_US + SECOND_US, START_US + 6 * SECOND_US,
                List.of(new ArchiveTimelineService.Sensor("paz-opr01", 5001, radar.id()),
                        new ArchiveTimelineService.Sensor("paz-opr02", 6000, radar.id())), "dana"));

        assertEquals("Salvo", event.name());
        List<Record> records = event.recordIds().stream().map(test.repo::record).toList();
        assertEquals(List.of("Salvo · paz-opr01 [5001]", "Salvo · paz-opr02 [6000]"), records.stream().map(Record::name).toList());
        assertEquals(List.of(List.of(5001), List.of(6000)), records.stream().map(Record::ports).toList());
        assertEquals(4, records.get(0).stats().messageCount(), "port 5001 only: its 4 datagrams are in the window");
        assertEquals(2, records.get(1).stats().messageCount(), "the capture ends at 2 s");
        assertEquals(START_US + SECOND_US, records.get(0).startUs());
        assertEquals(2, test.repo.files().size(), "each archive file stored once");
        assertEquals(radar.id(), test.catalog.taxonomy().categoryOfSensor("paz-opr01:5001").id());

        ArchiveTimelineService.Line mapped = timeline(service).lines().get(1);
        assertEquals("Radar", mapped.categoryName(), "the timeline shows the remembered category");
    }

    @Test
    void twoSensorsOfOneFileShareTheStoredFile() {
        Event event = service(500).cut(new ArchiveTimelineService.CutRequest("Both", "", START_US, START_US + 9 * SECOND_US,
                List.of(new ArchiveTimelineService.Sensor("paz-opr01", 5000, radar.id()),
                        new ArchiveTimelineService.Sensor("paz-opr01", 5001, radar.id())), "dana"));

        List<Record> records = event.recordIds().stream().map(test.repo::record).toList();
        assertEquals(2, records.size());
        assertEquals(records.get(0).fileId(), records.get(1).fileId());
    }

    @Test
    void badRequestsAreRefused() {
        ArchiveTimelineService service = service(500);

        assertEquals("TIMELINE_SENSOR_CATEGORY", assertThrows(ApiException.class, () -> service.cut(new ArchiveTimelineService.CutRequest(
                "X", "", START_US, START_US + SECOND_US, List.of(new ArchiveTimelineService.Sensor("paz-opr01", 5000, null)), "dana"))).code());
        assertEquals("TIMELINE_NO_SENSORS", assertThrows(ApiException.class, () -> service.cut(new ArchiveTimelineService.CutRequest(
                "X", "", START_US, START_US + SECOND_US, List.of(), "dana"))).code());
        assertEquals("TIMELINE_NOTHING_IN_WINDOW", assertThrows(ApiException.class, () -> service.cut(new ArchiveTimelineService.CutRequest(
                "X", "", START_US + 100 * SECOND_US, START_US + 200 * SECOND_US,
                List.of(new ArchiveTimelineService.Sensor("paz-opr01", 5000, radar.id())), "dana"))).code());
        assertEquals("TIMELINE_TOO_MANY_FILES", assertThrows(ApiException.class, () -> timeline(service(1))).code());
        assertEquals("INVALID_RANGE", assertThrows(ApiException.class,
                () -> service.timeline(new ArchiveTimelineService.TimelineRequest(START_US, START_US, 10))).code());
    }
}
