package com.pcapplayer.autotag.job;

import com.pcapplayer.autotag.archive.ArchiveService;
import com.pcapplayer.autotag.archive.InMemoryArchiveStore;
import com.pcapplayer.errorHandling.ApiException;
import com.pcapplayer.pcapProcessing.extract.ExtractionSettings;
import com.pcapplayer.pcapProcessing.script.EConnectionMode;
import com.pcapplayer.recordManagement.model.Category;
import com.pcapplayer.recordManagement.model.Record;
import com.pcapplayer.recordManagement.service.IcdService;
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
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static com.pcapplayer.autotag.job.TaggingCaptures.START_NANOS;
import static com.pcapplayer.autotag.job.TaggingCaptures.concat;
import static com.pcapplayer.autotag.job.TaggingCaptures.statuses;
import static com.pcapplayer.autotag.job.TaggingCaptures.tcpCapture;
import static com.pcapplayer.autotag.job.TaggingCaptures.tracks;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Event scans over a fake archive: pre-selection by LastModified, the capture's real time, relevance, saving. */
class EventScanJobTest {

    private static final long START_US = TimeUnit.NANOSECONDS.toMicros(START_NANOS);
    private static final long SECOND_US = 1_000_000L;
    private static final long HOUR_US = 3600 * SECOND_US;

    @TempDir
    Path dir;

    private TestCatalog test;
    private InMemoryArchiveStore archive;
    private TagJobService jobs;
    private Category radar;

    @BeforeEach
    void setUp() throws IOException {
        CaptureFiles.assumeLibpcap(dir);
        test = new TestCatalog(dir, SampleIcdMessages.icd()); // Status 0x0001 is the keep-alive here, Track 0x0002 is data
        radar = test.catalog.icds().setCategoryIcd(test.catalog.taxonomy().createCategory("Radar", EConnectionMode.TCP_SERVER).id(),
                "sample-v1");
        test.catalog.icds().saveSettings("sample-v1", new IcdService.SettingsRequest(null, null, List.of(1L), null, null));
        archive = new InMemoryArchiveStore();
        archive.put("sensors/a.pcap", tcpCapture(dir, concat(statuses(3), tracks(5, (byte) 1, 1))), START_US)
                .put("sensors/b.pcap", tcpCapture(dir, statuses(6)), START_US + HOUR_US / 2)
                .put("sensors/old/c.pcap", tcpCapture(dir, tracks(5, (byte) 1, 2)), START_US - 5 * HOUR_US);
        jobs = new TagJobService(test.repo, test.catalog, new ArchiveService(archive, 100), ExtractionSettings.defaults(),
                new TagJobService.Settings(100, 2, 1, 1e-6, dir.resolve("work"), TimeUnit.MINUTES.toMillis(10), HOUR_US), Clock.systemUTC());
    }

    @Test
    void relevantFilesAreSavedCutToTheEvent() throws InterruptedException {
        TagJob job = await(jobs.create(scan(radar, START_US, START_US + SECOND_US)).id());

        assertEquals(EJobPurpose.EVENT_SCAN, job.purpose());
        assertEquals(List.of("a.pcap", "b.pcap"), job.inputs().stream().map(JobInput::name).sorted().toList(),
                "old/c.pcap was written 5 h before the event: outside the 1 h margin, so not even downloaded");
        Map<String, FileResult> results = byName(job);
        assertEquals(EFileStatus.MATCHED_SAVED, results.get("a.pcap").status());
        assertEquals(EFileStatus.NOT_MATCHED, results.get("b.pcap").status(), "statuses only: keep-alives");
        assertEquals("sample-v1", results.get("b.pcap").icdId());

        Record saved = test.repo.record(results.get("a.pcap").recordIds().get(0));
        assertEquals("sample-v1", saved.icdId());
        assertTrue(saved.startUs() >= START_US && saved.endUs() <= START_US + SECOND_US, "cut to the event's range");
        assertEquals(List.of(), saved.tagIds());
        assertEquals(1, jobs.list(EJobPurpose.EVENT_SCAN).size());
        assertTrue(jobs.list().isEmpty(), "the auto-tagging list does not show event scans");
    }

    @Test
    void filesOutsideTheEventAreNotDecoded() throws InterruptedException {
        TagJob job = await(jobs.create(scan(radar, START_US + 10 * SECOND_US, START_US + 20 * SECOND_US)).id());

        assertTrue(job.results().stream().allMatch(result -> result.status() == EFileStatus.OUT_OF_RANGE));
        assertTrue(test.repo.records().isEmpty());
    }

    @Test
    void withoutACategoryIcdEachFileGetsTheIcdThatFits() throws InterruptedException {
        Category unknown = test.catalog.taxonomy().createCategory("Unknown", EConnectionMode.TCP_SERVER);

        TagJob job = await(jobs.create(scan(unknown, START_US, START_US + SECOND_US)).id());

        FileResult a = byName(job).get("a.pcap");
        assertEquals(EFileStatus.MATCHED_SAVED, a.status());
        assertEquals("sample-v1", a.icdId(), "detected");
        assertEquals("sample-v1", test.repo.record(a.recordIds().get(0)).icdId());
    }

    @Test
    void relevantPartsOnlySavesOneRecordPerPart() throws Exception {
        Category udp = test.catalog.icds().setCategoryIcd(test.catalog.taxonomy().createCategory("Sensors", EConnectionMode.UDP_SERVER).id(),
                "sample-v1");
        archive.put("parts/two-stretches.pcap", udpCapture(), START_US);
        TagJobService.CreateRequest request = new TagJobService.CreateRequest(udp.id(), List.of(), false, ESourceKind.ARCHIVE_FOLDER, null, null,
                "parts", true, null, null, "tester", EJobPurpose.EVENT_SCAN, START_US, START_US + 100 * SECOND_US, true);

        TagJob job = await(jobs.create(request).id());

        FileResult result = job.results().get(0);
        assertEquals(EFileStatus.MATCHED_SAVED, result.status());
        assertEquals(2, result.recordIds().size(), "two stretches a minute apart: two parts");
        List<Record> saved = result.recordIds().stream().map(test.repo::record).toList();
        assertEquals(List.of("two-stretches (part 1)", "two-stretches (part 2)"), saved.stream().map(Record::name).toList());
        assertTrue(saved.get(0).endUs() < START_US + 10 * SECOND_US, "the first part ends soon after its stretch");
        assertTrue(saved.get(1).startUs() > START_US + 50 * SECOND_US, "the second starts shortly before its stretch");
        assertEquals(saved.get(0).fileId(), saved.get(1).fileId(), "the capture is stored once");
    }

    /** UDP to port 5100 for 70 s: a status every 5 s, tracks at 0-2 s and 60-62 s. */
    private byte[] udpCapture() throws IOException {
        List<CaptureFiles.Frame> frames = new ArrayList<>();
        long start = START_NANOS;

        for (int second = 0; second <= 70; second++) {
            long at = start + second * 1_000_000_000L;
            if (second % 5 == 0) frames.add(udpFrame(at, SampleIcdMessages.status(second, 0, 0)));
            if (second <= 2 || (second >= 60 && second <= 62)) frames.add(udpFrame(at + 1000, SampleIcdMessages.track(second, 0, 0, 0, 0,
                    new SampleIcdMessages.TargetValues(1, 32f, 34f, (short) 100, 0, (byte) 1))));
        }
        return Files.readAllBytes(CaptureFiles.writePcap(dir.resolve("two.pcap"), CaptureFiles.LINKTYPE_ETHERNET, frames));
    }

    private static CaptureFiles.Frame udpFrame(long atNanos, byte[] message) {
        return new CaptureFiles.Frame(atNanos, Frames.ethernet(Frames.ipv4("10.0.0.30",
                "10.0.0.10", Frames.PROTO_UDP, Frames.udp(40_000, 5100, message))));
    }

    @Test
    void anEventScanReadsTheArchiveOnly() {
        TagJobService.CreateRequest local = new TagJobService.CreateRequest(radar.id(), List.of(), false, ESourceKind.LOCAL_FILES,
                List.of(new JobInput("x.pcap", null, 10)), null, null, false, null, null, "tester", EJobPurpose.EVENT_SCAN,
                START_US, START_US, null);
        assertEquals("EVENT_SCAN_ARCHIVE_ONLY", assertThrows(ApiException.class, () -> jobs.create(local)).code());

        TagJobService.CreateRequest noRange = new TagJobService.CreateRequest(radar.id(), List.of(), false, ESourceKind.ARCHIVE_FOLDER,
                null, null, "sensors", true, null, null, "tester", EJobPurpose.EVENT_SCAN, null, null, null);
        assertEquals("TIME_REQUIRED", assertThrows(ApiException.class, () -> jobs.create(noRange)).code());
    }

    private static TagJobService.CreateRequest scan(Category category, long fromUs, long toUs) {
        return new TagJobService.CreateRequest(category.id(), List.of(), false, ESourceKind.ARCHIVE_FOLDER, null, null, "sensors", true,
                null, null, "tester", EJobPurpose.EVENT_SCAN, fromUs, toUs, null);
    }

    private TagJob await(String id) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 60_000;

        while (System.currentTimeMillis() < deadline) {
            TagJob job = jobs.get(id, null);
            if (job.status().finished()) return job;
            Thread.sleep(20);
        }
        throw new AssertionError("job did not finish");
    }

    private static Map<String, FileResult> byName(TagJob job) {
        return job.results().stream().collect(Collectors.toMap(FileResult::name, result -> result));
    }
}
