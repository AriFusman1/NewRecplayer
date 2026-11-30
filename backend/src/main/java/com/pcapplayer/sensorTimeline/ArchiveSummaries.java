package com.pcapplayer.sensorTimeline;

import com.pcapplayer.autotag.archive.ArchiveObject;
import com.pcapplayer.autotag.archive.ArchiveStore;
import com.pcapplayer.common.Json;
import com.pcapplayer.pcapProcessing.capture.OpenedPcap;
import com.pcapplayer.pcapProcessing.capture.PcapInputOpener;
import com.pcapplayer.pcapProcessing.summary.CaptureScanner;
import com.pcapplayer.pcapProcessing.summary.CaptureSummary;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The capture summaries of archive files (packets per port over time), each read once: kept in memory and as JSON in
 * a local folder, keyed by the object's key, size and LastModified, so a changed object is read again.
 */
final class ArchiveSummaries {

    private static final Logger LOG = Logger.getLogger(ArchiveSummaries.class.getName());

    /** What is kept for one object: its summary, or that it is not a readable pcap. */
    record Cached(boolean pcap, CaptureSummary summary) {
    }

    private final ArchiveStore store;
    private final CaptureScanner scanner;
    private final Path dir;
    private final Map<String, Cached> memory = new ConcurrentHashMap<>();

    /** @param dir where the summaries are kept, and the downloads while they are read */
    ArchiveSummaries(ArchiveStore store, CaptureScanner scanner, Path dir) {
        this.store = store;
        this.scanner = scanner;
        this.dir = dir;
    }

    /** The object's summary, or null when it is not a pcap or cannot be read (logged). */
    CaptureSummary summary(ArchiveObject object) {
        String key = cacheKey(object);
        Cached cached = memory.computeIfAbsent(key, ignored -> loadOrRead(object, key));
        return cached.pcap() ? cached.summary() : null;
    }

    /** Downloads the object (a gzip layer removed) to {@code target}; the caller deletes it. */
    OpenedPcap download(ArchiveObject object, Path target) throws IOException {
        Files.createDirectories(target.getParent());

        try (InputStream in = store.open(object.key())) {
            return PcapInputOpener.open(in, object.fileName(), target);
        }
    }

    private Cached loadOrRead(ArchiveObject object, String key) {
        Path file = dir.resolve(hash(key) + ".json");

        try {
            if (Files.exists(file)) return Json.read(Files.readAllBytes(file), Cached.class);
        } catch (IOException | RuntimeException e) {
            LOG.log(Level.FINE, "Unreadable cached summary " + file + ", reading the object again", e);
        }
        Cached cached = read(object);

        try {
            Files.createDirectories(dir);
            Files.write(file, Json.bytes(cached));
        } catch (IOException e) {
            LOG.log(Level.WARNING, "Cannot keep the summary of " + object.key(), e);
        }
        return cached;
    }

    private Cached read(ArchiveObject object) {
        Path work = dir.resolve("work").resolve(UUID.randomUUID() + ".pcap");

        try {
            OpenedPcap opened = download(object, work);
            if (!opened.isPcap()) return new Cached(false, null);
            return new Cached(true, scanner.scan(opened.path()));
        } catch (IOException | RuntimeException e) {
            LOG.log(Level.WARNING, "Cannot read archive file " + object.key(), e);
            return new Cached(false, null);
        } finally {
            try {
                Files.deleteIfExists(work);
            } catch (IOException ignored) {
                // a temp file
            }
        }
    }

    private static String cacheKey(ArchiveObject object) {
        return object.key() + "|" + object.size() + "|" + object.lastModifiedUs();
    }

    private static String hash(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
