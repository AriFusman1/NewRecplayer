package com.pcapplayer.sensorTimeline;

import com.pcapplayer.autotag.archive.ArchiveObject;
import com.pcapplayer.common.Json;
import com.pcapplayer.icd.decode.ScriptDecoder;
import com.pcapplayer.icd.model.IcdDefinition;
import com.pcapplayer.pcapProcessing.capture.OpenedPcap;
import com.pcapplayer.pcapProcessing.extract.ExtractionFilter;
import com.pcapplayer.pcapProcessing.extract.MessageExtractor;
import com.pcapplayer.pcapProcessing.script.EConnectionMode;
import com.pcapplayer.pcapProcessing.script.ReplayScript;
import com.pcapplayer.pcapProcessing.summary.CaptureSummary;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The decoded messages of archive files, per sensor port and message type, in {@value #SLOT_US} µs slots of epoch
 * time, so any range and zoom can be drawn from them. Each file is downloaded and decoded once per port and ICD:
 * kept in memory and as JSON in a local folder, keyed by the object (key, size, LastModified), the port, the
 * connection mode and the ICD's content, so a changed object or an edited ICD is decoded again.
 */
final class ArchiveMessageCounts {

    private static final Logger LOG = Logger.getLogger(ArchiveMessageCounts.class.getName());

    /** Slot length: 100 ms. */
    static final long SLOT_US = 100_000;

    /** One port of a file to decode: the side the mode plays, with this ICD. */
    record PortJob(int port, EConnectionMode mode, IcdDefinition icd) {
    }

    /** One message type: its messages per slot (slot = epoch µs / {@value #SLOT_US}), only slots with messages. */
    record TypeSlots(long opcode, String name, TreeMap<Long, Long> slots) {
    }

    /** What is kept for one file and port. */
    record Cached(List<TypeSlots> types) {
    }

    private final ArchiveSummaries summaries;
    private final MessageExtractor extractor;
    private final Path dir;
    private final Map<String, Cached> memory = new ConcurrentHashMap<>();

    ArchiveMessageCounts(ArchiveSummaries summaries, MessageExtractor extractor, Path dir) {
        this.summaries = summaries;
        this.extractor = extractor;
        this.dir = dir;
    }

    /**
     * The message types of each port of a file; ports not decoded before are decoded now, from one download.
     *
     * @return port → its types (a port that cannot be decoded has none)
     */
    Map<Integer, List<TypeSlots>> counts(ArchiveObject object, CaptureSummary summary, List<PortJob> jobs) {
        Map<Integer, List<TypeSlots>> result = new LinkedHashMap<>();
        Map<PortJob, String> missing = new LinkedHashMap<>();

        for (PortJob job : jobs) {
            String key = cacheKey(object, job);
            Cached cached = memory.computeIfAbsent(key, this::loadStored);
            if (cached != null) result.put(job.port(), cached.types());
            else missing.put(job, key);
        }
        if (!missing.isEmpty()) decode(object, summary, missing, result);
        return result;
    }

    private void decode(ArchiveObject object, CaptureSummary summary, Map<PortJob, String> missing, Map<Integer, List<TypeSlots>> result) {
        Path work = dir.resolve("work").resolve(UUID.randomUUID() + ".pcap");

        try {
            OpenedPcap opened = summaries.download(object, work);


            for (Map.Entry<PortJob, String> entry : missing.entrySet()) {
                Cached cached = opened.isPcap() ? decodePort(opened.path(), summary, entry.getKey()) : new Cached(List.of());
                keep(entry.getValue(), cached);
                result.put(entry.getKey().port(), cached.types());
            }
        } catch (IOException | RuntimeException e) {
            LOG.log(Level.WARNING, "Cannot decode archive file " + object.key(), e);
            missing.keySet().forEach(job -> result.putIfAbsent(job.port(), List.of()));
        } finally {
            try {
                Files.deleteIfExists(work);
            } catch (IOException ignored) {
                // a temp file
            }
        }
    }

    private Cached decodePort(Path pcap, CaptureSummary summary, PortJob job) throws IOException {
        ExtractionFilter filter = ExtractionFilter.ofMicros(job.mode(), List.of(job.port()), null, summary.startUs(), summary.endUs());
        ReplayScript script = extractor.extract(pcap, filter).script();
        Map<Long, TypeSlots> types = new TreeMap<>();

        ScriptDecoder.decode(script, filter.startNanos(), job.icd(), message -> {
            if (message.flow() == null) return;
            int port = job.mode().filterOnDestination() ? message.flow().dstPort() : message.flow().srcPort();
            if (port != job.port()) return;
            long slot = TimeUnit.NANOSECONDS.toMicros(message.captureTsNanos()) / SLOT_US;
            types.computeIfAbsent(message.opcode(), opcode -> new TypeSlots(opcode, message.name(), new TreeMap<>()))
                    .slots().merge(slot, 1L, Long::sum);
        });
        return new Cached(List.copyOf(types.values()));
    }

    private Cached loadStored(String key) {
        Path file = dir.resolve(hash(key) + ".json");

        try {
            return Files.exists(file) ? Json.read(Files.readAllBytes(file), Cached.class) : null;
        } catch (IOException | RuntimeException e) {
            LOG.log(Level.FINE, "Unreadable cached message counts " + file + ", decoding again", e);
            return null;
        }
    }

    private void keep(String key, Cached cached) {
        memory.put(key, cached);

        try {
            Files.createDirectories(dir);
            Files.write(dir.resolve(hash(key) + ".json"), Json.bytes(cached));
        } catch (IOException e) {
            LOG.log(Level.WARNING, "Cannot keep decoded message counts", e);
        }
    }

    private static String cacheKey(ArchiveObject object, PortJob job) {
        return object.key() + "|" + object.size() + "|" + object.lastModifiedUs() + "|" + job.port() + "|" + job.mode() + "|"
                + hash(new String(Json.bytes(job.icd()), StandardCharsets.UTF_8));
    }

    private static String hash(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
