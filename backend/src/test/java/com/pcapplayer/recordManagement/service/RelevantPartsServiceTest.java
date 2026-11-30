package com.pcapplayer.recordManagement.service;

import com.pcapplayer.errorHandling.ApiException;
import com.pcapplayer.pcapProcessing.script.EConnectionMode;
import com.pcapplayer.recordManagement.model.Category;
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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Relevant parts of an upload, on a real capture: tracks at 0-2 s and 8-9 s, statuses (keep-alives) all along. */
class RelevantPartsServiceTest {

    private static final long CAPTURE_US = 1_700_000_000_000_000L;
    private static final long SECOND_US = 1_000_000L;
    private static final int PORT = 5100;

    @TempDir
    Path dir;

    private TestCatalog test;
    private Category radar;
    private UploadService.Upload upload;

    @BeforeEach
    void setUp() throws IOException {
        CaptureFiles.assumeLibpcap(dir);
        test = new TestCatalog(dir, SampleIcdMessages.icd());
        radar = test.catalog.icds().setCategoryIcd(test.catalog.taxonomy().createCategory("Radar", EConnectionMode.UDP_SERVER).id(), "sample-v1");
        test.catalog.icds().saveSettings("sample-v1", new IcdService.SettingsRequest(null, null, List.of(1L), null, null)); // Status
        upload = upload();
    }

    /** Every 500 ms for 10 s: a status; at 0-2 s and 8-9 s also a track. */
    private UploadService.Upload upload() throws IOException {
        List<Frame> frames = new ArrayList<>();

        for (int i = 0; i <= 20; i++) {
            long atUs = CAPTURE_US + i * SECOND_US / 2;
            frames.add(udp(atUs, SampleIcdMessages.status(i, 0, 0)));
            double seconds = i / 2.0;
            boolean tracking = seconds <= 2 || (seconds >= 8 && seconds <= 9);
            if (tracking) frames.add(udp(atUs + 1000, SampleIcdMessages.track(i, 0, 0, 0, 0,
                    new SampleIcdMessages.TargetValues(1, 32f, 34f, (short) 100, 0, (byte) 1))));
        }
        Path pcap = CaptureFiles.writePcap(dir.resolve("parts.pcap"), CaptureFiles.LINKTYPE_ETHERNET, frames);
        Path temp = test.uploads.newTempPath();
        Files.copy(pcap, temp);
        return test.uploads.register(temp, "parts.pcap", "test");
    }

    private static Frame udp(long atUs, byte[] message) {
        return new Frame(TimeUnit.MICROSECONDS.toNanos(atUs),
                Frames.ethernet(Frames.ipv4("10.0.0.30", "10.0.0.10", Frames.PROTO_UDP, Frames.udp(40_000, PORT, message))));
    }

    private RelevantPartsService.Result find(Category category, Double gap, Double margin) {
        RecordService.Draft draft = new RecordService.Draft(upload.id(), null, category.id(), List.of(PORT), null,
                upload.summary().startUs(), upload.summary().endUs());
        return test.catalog.relevantParts().find(new RelevantPartsService.Request(draft, null, gap, margin, null));
    }

    @Test
    void theTrackingStretchesAreTheParts() {
        RelevantPartsService.Result result = find(radar, 3.0, 0.5);

        assertEquals("sample-v1", result.icdId());
        assertFalse(result.icdDetected());
        assertEquals(2, result.parts().size());
        RelevantPartsService.Part first = result.parts().get(0);
        RelevantPartsService.Part second = result.parts().get(1);
        assertEquals(CAPTURE_US, first.startUs(), "starts with the capture (the margin stays inside it)");
        assertTrue(first.endUs() > CAPTURE_US + 2 * SECOND_US && first.endUs() < CAPTURE_US + 3 * SECOND_US);
        assertTrue(second.startUs() > CAPTURE_US + 7 * SECOND_US && second.startUs() < CAPTURE_US + 8 * SECOND_US);
        assertEquals(5, first.relevantCount());
        assertEquals(3, second.relevantCount());
        assertEquals(21, result.keepAliveCount());
    }

    @Test
    void aLargeGapJoinsThemAndDefaultsApply() {
        assertEquals(1, find(radar, 10.0, 0.0).parts().size(), "6 s apart: one part with a 10 s gap");
        assertEquals(1, find(radar, null, null).parts().size(), "default gap 30 s");
    }

    @Test
    void withoutAnIcdTheBestFitIsUsed() {
        Category plain = test.catalog.taxonomy().createCategory("Plain", EConnectionMode.UDP_SERVER);

        RelevantPartsService.Result result = find(plain, 3.0, 0.5);

        assertTrue(result.icdDetected());
        assertEquals("sample-v1", result.icdId());
        assertEquals(2, result.parts().size());
    }

    @Test
    void portsAreRequired() {
        RecordService.Draft noPorts = new RecordService.Draft(upload.id(), null, radar.id(), List.of(), null, 0, 0);
        assertEquals("PORTS_REQUIRED", assertThrows(ApiException.class,
                () -> test.catalog.relevantParts().find(new RelevantPartsService.Request(noPorts, null, null, null, null))).code());
    }
}
