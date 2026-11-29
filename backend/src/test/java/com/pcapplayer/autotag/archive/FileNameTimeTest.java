package com.pcapplayer.autotag.archive;

import com.pcapplayer.errorHandling.ApiException;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Capture times read from file names, and archive selection by them. */
class FileNameTimeTest {

    private static long us(String isoLocal, String zone) {
        Instant instant = ZonedDateTime.of(LocalDateTime.parse(isoLocal), ZoneId.of(zone)).toInstant();
        return ChronoUnit.MICROS.between(Instant.EPOCH, instant);
    }

    @Test
    void theTimeIsFoundAnywhereInTheNameInIsraelTime() {
        FileNameTime names = FileNameTime.of("yyyy-MM-dd_HH-mm-ss", null);

        assertEquals(us("2026-11-03T14:05:00", "Asia/Jerusalem"), names.parseUs("radar_2026-11-03_14-05-00.pcap"));
        assertEquals(us("2026-07-01T09:00:30", "Asia/Jerusalem"), names.parseUs("2026-07-01_09-00-30-site-a.pcapng.gz"),
                "summer time is handled by the zone");
        assertNull(names.parseUs("capture.pcap"));
    }

    @Test
    void otherPatternsZonesAndQuotes() {
        assertEquals(us("2026-11-03T14:05:00", "UTC"), FileNameTime.of("yyyyMMdd'T'HHmmss", "UTC").parseUs("cap_20261103T140500.pcap"));
        assertEquals(us("2026-11-03T00:00:00", "Asia/Jerusalem"), FileNameTime.of("dd.MM.yyyy", null).parseUs("a-03.11.2026.pcap"),
                "a date alone is midnight");
        assertEquals(us("2026-11-03T14:05:00.250", "UTC"), FileNameTime.of("yyyyMMddHHmmssSSS", "UTC").parseUs("x20261103140500250.pcap"));
    }

    @Test
    void aMatchThatIsNoRealDateIsSkipped() {
        FileNameTime names = FileNameTime.of("yyyyMMdd", "UTC");

        assertEquals(us("2026-11-03T00:00:00", "UTC"), names.parseUs("id99991399_20261103.pcap"), "9999-13-99 is not a date");
        assertNull(names.parseUs("id99991399.pcap"));
    }

    @Test
    void noPatternMeansNoTimeAndBadPatternsAreRefused() {
        assertNull(FileNameTime.of(null, null));
        assertNull(FileNameTime.of("  ", null));
        assertEquals("INVALID_FILE_NAME_PATTERN", assertThrows(ApiException.class, () -> FileNameTime.of("HH-mm", null)).code(), "no date");
        assertEquals("INVALID_FILE_NAME_PATTERN", assertThrows(ApiException.class, () -> FileNameTime.of("yyyy-MM-dd EEE", null)).code());
        assertEquals("INVALID_FILE_NAME_PATTERN", assertThrows(ApiException.class, () -> FileNameTime.of("yyyy-MM-dd", "Mars/Base")).code());
        assertEquals("INVALID_FILE_NAME_PATTERN", assertThrows(ApiException.class, () -> FileNameTime.of("yyyy-MM-dd'x", null)).code());
    }

    @Test
    void selectionUsesTheNameTimeElseLastModified() {
        long day = 86_400_000_000L;
        long nov3 = us("2026-11-03T12:00:00", "Asia/Jerusalem");
        ArchiveObject named = new ArchiveObject("a/radar_2026-11-03_12-00-00.pcap", 10, nov3 + 5 * day); // written days later
        ArchiveObject unnamed = new ArchiveObject("a/capture.pcap", 10, nov3);
        ArchiveObject namedOther = new ArchiveObject("a/radar_2026-10-01_12-00-00.pcap", 10, nov3);
        TimeSpan span = new TimeSpan(nov3 - 3_600_000_000L, nov3 + 3_600_000_000L);

        List<ArchiveObject> byName = ArchiveSelection.filter(List.of(named, unnamed, namedOther), span, FileNameTime.of("yyyy-MM-dd_HH-mm-ss", null));
        List<ArchiveObject> byLastModified = ArchiveSelection.filter(List.of(named, unnamed, namedOther), span);

        assertEquals(List.of(named, unnamed), byName, "the October name wins over its LastModified");
        assertEquals(List.of(unnamed, namedOther), byLastModified);
    }

    @Test
    void theServiceUsesTheConfiguredPatternUnlessARunGivesItsOwn() {
        long nov3 = us("2026-11-03T12:00:00", "Asia/Jerusalem");
        InMemoryArchiveStore store = new InMemoryArchiveStore()
                .put("s/radar_2026-11-03_12-00-00.pcap", new byte[] {1}, nov3 + 86_400_000_000L)
                .put("s/sonar_20261103-120000.pcap", new byte[] {1}, 0);
        ArchiveService archive = new ArchiveService(store, 100, "yyyy-MM-dd_HH-mm-ss", null);
        TimeSpan span = new TimeSpan(nov3 - 1, nov3 + 1);

        assertEquals(1, archive.selectFolder("s", true, span, archive.names(null)).size(), "configured: radar");
        assertEquals("s/sonar_20261103-120000.pcap",
                archive.selectFolder("s", true, span, archive.names("yyyyMMdd-HHmmss")).get(0).key(), "the run's own: sonar");
        assertEquals(0, archive.selectFolder("s", true, span, archive.names("")).size(), "none: LastModified only");
        assertEquals(1, archive.preview(archive.selectFolder("s", true, null), archive.names(null)).namedCount());
        assertThrows(ApiException.class, () -> new ArchiveService(store, 100, "HH", null), "a bad configured pattern fails at startup");
    }
}
