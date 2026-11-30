package com.pcapplayer.recordManagement.service;

import com.pcapplayer.errorHandling.ApiException;
import com.pcapplayer.pcapProcessing.script.EConnectionMode;
import com.pcapplayer.pcapProcessing.summary.CaptureSummary;
import com.pcapplayer.recordManagement.model.Category;
import com.pcapplayer.recordManagement.model.Event;
import com.pcapplayer.recordManagement.model.PcapFile;
import com.pcapplayer.recordManagement.model.Record;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The sensors timeline over stored capture summaries, and cutting a window into records and an event. */
class SensorTimelineServiceTest {

    private static final long SECOND = 1_000_000;
    private static final long S = 1_700_000_000_000_000L;

    @TempDir
    Path dir;

    private CatalogFixture fixture;
    private SensorTimelineService timeline;
    private Category radar;
    private PcapFile file;
    private Record both;

    @BeforeEach
    void setUp() throws IOException {
        fixture = new CatalogFixture(dir);
        timeline = fixture.catalog.sensorTimeline();
        radar = fixture.category("Radar", EConnectionMode.UDP_SERVER);
        // ten 1-second buckets: port 5000 has 1..10 packets, port 5001 9 packets in buckets 4 and 5
        file = storeFile("two-ports.pcap", List.of(
                new CaptureSummary.Endpoint("UDP", "dst", 5000, 55, 0, List.of(), 0, new int[]{1, 2, 3, 4, 5, 6, 7, 8, 9, 10}),
                new CaptureSummary.Endpoint("UDP", "dst", 5001, 18, 0, List.of(), 4, new int[]{9, 9}),
                new CaptureSummary.Endpoint("UDP", "src", 40000, 73, 0, List.of(), 0, new int[]{1})));
        both = record("both", List.of(5000, 5001), S, S + 9 * SECOND);
    }

    private PcapFile storeFile(String name, List<CaptureSummary.Endpoint> endpoints) throws IOException {
        Path content = Files.write(dir.resolve(name), new byte[]{1, 2, 3});
        CaptureSummary summary = new CaptureSummary("pcap", 10, S, S + 10 * SECOND - 1, 0, 73, endpoints, List.of(), SECOND, new long[10]);
        PcapFile stored = new PcapFile(name + "-id", name + "-sha", name, "pcap", 3, "pcap", "test", 0, summary);
        fixture.repo.putFile(stored, content);
        return stored;
    }

    private Record record(String name, List<Integer> ports, long startUs, long endUs) {
        return fixture.catalog.records().create(new RecordService.CreateRequest(null, file.id(), name, "", radar.id(), List.of(),
                ports, null, startUs, endUs, "test", "NEW_NAME", null));
    }

    @Test
    void eachPortOfACategoryIsALineOfPackets() {
        SensorTimelineService.Timeline result = timeline.timeline(S, S + 10 * SECOND - 1, 10);

        assertEquals(SECOND, result.binUs());
        assertEquals(1, result.records());
        assertEquals(2, result.lines().size(), "the client port is not a sensor of a UDP server category");
        SensorTimelineService.Line first = result.lines().get(0);
        assertEquals("Radar", first.categoryName());
        assertEquals(5000, first.port());
        assertEquals(55, first.packets());
        assertArrayEquals(new long[]{1, 2, 3, 4, 5, 6, 7, 8, 9, 10}, first.counts());
        assertArrayEquals(new long[]{0, 0, 0, 0, 9, 9, 0, 0, 0, 0}, result.lines().get(1).counts());
    }

    @Test
    void recordsSharingAFileCountItsPacketsOnce() {
        record("part", List.of(5000), S + 2 * SECOND, S + 5 * SECOND);

        assertEquals(55, timeline.timeline(S, S + 10 * SECOND - 1, 10).lines().get(0).packets());
    }

    @Test
    void onlyTheRangeIsCountedAndItsBinsFollowTheZoom() {
        SensorTimelineService.Timeline zoomed = timeline.timeline(S + 4 * SECOND, S + 6 * SECOND - 1, 2);

        assertArrayEquals(new long[]{5, 6}, zoomed.lines().get(0).counts());
        assertArrayEquals(new long[]{9, 9}, zoomed.lines().get(1).counts());
        assertEquals(List.of(), timeline.timeline(S + 20 * SECOND, S + 30 * SECOND, 10).lines());
    }

    @Test
    void cuttingAWindowMakesARecordPerSensorAndAnEvent() {
        Event event = timeline.cut(new SensorTimelineService.CutRequest("Launch", "salvo", S + 3 * SECOND, S + 6 * SECOND,
                List.of(new SensorTimelineService.Sensor(radar.id(), 5001)), "dana"));

        assertEquals("Launch", event.name());
        assertEquals(S + 3 * SECOND, event.fromUs());
        assertEquals(1, event.recordIds().size());
        Record cut = fixture.repo.record(event.recordIds().get(0));
        assertEquals("Launch · Radar [5001]", cut.name());
        assertEquals(List.of(5001), cut.ports());
        assertEquals(S + 3 * SECOND, cut.startUs());
        assertEquals(S + 6 * SECOND, cut.endUs());
        assertEquals(file.id(), cut.fileId(), "on the same stored file");
        assertEquals("dana", cut.createdBy());
        assertEquals(both.id(), fixture.repo.record(both.id()).id(), "the source record stays");
    }

    @Test
    void severalRecordsOfOneFileInTheWindowBecomeOneCut() {
        record("part", List.of(5000), S + 2 * SECOND, S + 5 * SECOND);

        Event event = timeline.cut(new SensorTimelineService.CutRequest("Joined", "", S + SECOND, S + 8 * SECOND,
                List.of(new SensorTimelineService.Sensor(radar.id(), 5000)), "dana"));

        assertEquals(1, event.recordIds().size());
        Record cut = fixture.repo.record(event.recordIds().get(0));
        assertEquals(S + SECOND, cut.startUs());
        assertEquals(S + 8 * SECOND, cut.endUs());
    }

    @Test
    void badCutsAreRefused() {
        SensorTimelineService.Sensor sensor = new SensorTimelineService.Sensor(radar.id(), 5000);
        timeline.cut(new SensorTimelineService.CutRequest("Launch", "", S, S + SECOND, List.of(sensor), "dana"));

        assertEquals("EVENT_NAME_TAKEN", assertThrows(ApiException.class, () -> timeline.cut(
                new SensorTimelineService.CutRequest("launch", "", S, S + SECOND, List.of(sensor), "dana"))).code());
        assertEquals("TIMELINE_NO_SENSORS", assertThrows(ApiException.class, () -> timeline.cut(
                new SensorTimelineService.CutRequest("Other", "", S, S + SECOND, List.of(), "dana"))).code());
        assertEquals("TIMELINE_NOTHING_IN_WINDOW", assertThrows(ApiException.class, () -> timeline.cut(
                new SensorTimelineService.CutRequest("Later", "", S + 20 * SECOND, S + 30 * SECOND, List.of(sensor), "dana"))).code());
        assertEquals("INVALID_RANGE", assertThrows(ApiException.class, () -> timeline.timeline(S + SECOND, S, 10)).code());
        assertEquals("INVALID_BINS", assertThrows(ApiException.class, () -> timeline.timeline(S, S + SECOND, 0)).code());
    }
}
