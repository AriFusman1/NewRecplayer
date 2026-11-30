package com.pcapplayer.autotag.job;

import com.pcapplayer.autotag.archive.ArchiveService;
import com.pcapplayer.autotag.archive.InMemoryArchiveStore;
import com.pcapplayer.autotag.rules.RuleCondition;
import com.pcapplayer.autotag.rules.TagRule;
import com.pcapplayer.pcapProcessing.extract.ExtractionSettings;
import com.pcapplayer.pcapProcessing.script.EConnectionMode;
import com.pcapplayer.recordManagement.model.Category;
import com.pcapplayer.testSupport.CaptureFiles;
import com.pcapplayer.testSupport.SampleIcdMessages;
import com.pcapplayer.testSupport.TestCatalog;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static com.pcapplayer.autotag.job.TaggingCaptures.tcpCapture;
import static com.pcapplayer.autotag.job.TaggingCaptures.tracks;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Jobs with two pods sharing one catalog: a job belongs to the pod that created it; start and cancel asked of the
 * other pod reach it; a job whose pod died is failed, and a living pod's jobs are left alone.
 */
class TagJobClusterTest {

    @TempDir
    Path dir;

    private final FakeJobCluster cluster = new FakeJobCluster();
    private TestCatalog test;
    private TagJobService a;
    private TagJobService b;
    private Category category;
    private String ruleId;

    @BeforeEach
    void setUp() throws IOException {
        CaptureFiles.assumeLibpcap(dir);
        test = new TestCatalog(dir, SampleIcdMessages.icd());
        category = test.catalog.icds().setCategoryIcd(test.catalog.taxonomy().createCategory("Radar", EConnectionMode.TCP_SERVER).id(),
                "sample-v1");
        ruleId = test.catalog.tagRules().create(category.id(), new TagRule(null, "Tracks", List.of(RuleCondition.count(2, 1)))).id();
        a = service("pod-a");
        b = service("pod-b");
    }

    private TagJobService service(String pod) {
        TagJobService service = new TagJobService(test.repo, test.catalog, new ArchiveService(new InMemoryArchiveStore(), 100),
                ExtractionSettings.defaults(), new TagJobService.Settings(100, 1, 1, 1e-6, dir.resolve("work-" + pod), 60_000, 0),
                Clock.systemUTC(), cluster.as(pod));
        cluster.register(pod, service);
        return service;
    }

    private TagJob localJobOnA() {
        return a.create(new TagJobService.CreateRequest(category.id(), List.of(ruleId), false, ESourceKind.LOCAL_FILES,
                List.of(new JobInput("x.pcap", null, 10)), null, null, false, null, null, "dana", null, null, null, null));
    }

    @Test
    void aJobBelongsToThePodThatCreatedIt() {
        TagJob job = localJobOnA();

        assertEquals("pod-a", job.ownerPod());
        assertNull(a.remoteOwner(job.id()));
        assertEquals("pod-a", b.remoteOwner(job.id()), "b sends requests about it to a");
    }

    @Test
    void startAskedOfAnotherPodRunsTheJobWhereItsFilesAre() throws Exception {
        TagJob job = localJobOnA();
        Files.write(a.uploadTarget(job.id(), 0), tcpCapture(dir, tracks(3, (byte) 1, 1)));
        a.fileReceived(job.id(), 0);

        b.start(job.id());

        TagJob done = await(job.id());
        assertEquals(ETagJobStatus.DONE, done.status());
        assertEquals(EFileStatus.MATCHED_SAVED, done.results().get(0).status(), "the file uploaded to a was tagged on a");
    }

    @Test
    void cancelAskedOfAnotherPodReachesTheJob() {
        TagJob job = localJobOnA();

        TagJob cancelled = b.cancel(job.id());

        assertEquals(ETagJobStatus.CANCELLED, cancelled.status());
        assertEquals(ETagJobStatus.CANCELLED, test.repo.tagJob(job.id()).status());
    }

    @Test
    void aJobOfADeadPodIsFailed() {
        TagJob job = localJobOnA();
        b.recoverInterrupted();
        b.purgeAbandoned();
        assertEquals(ETagJobStatus.UPLOADING, test.repo.tagJob(job.id()).status(), "a is alive: its job is left alone");

        cluster.kill("pod-a");
        b.purgeAbandoned();

        TagJob failed = test.repo.tagJob(job.id());
        assertEquals(ETagJobStatus.FAILED, failed.status());
        assertEquals(TagJobService.INTERRUPTED, failed.failureReason());
        assertNull(b.remoteOwner(job.id()), "nothing to send to a dead pod");
    }

    private TagJob await(String id) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);

        while (System.nanoTime() < deadline) {
            TagJob job = a.get(id, null);
            if (job.status().finished()) return job;
            Thread.sleep(20);
        }
        throw new AssertionError("job did not finish");
    }
}
