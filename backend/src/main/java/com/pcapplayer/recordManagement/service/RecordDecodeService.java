package com.pcapplayer.recordManagement.service;

import com.pcapplayer.common.Strings;
import com.pcapplayer.errorHandling.ApiException;
import com.pcapplayer.icd.analysis.CollectingAnalyzer;
import com.pcapplayer.icd.analysis.DecodeReport;
import com.pcapplayer.icd.analysis.IcdDetector;
import com.pcapplayer.icd.analysis.MessageCountAnalyzer;
import com.pcapplayer.icd.decode.DecodeStats;
import com.pcapplayer.icd.decode.ScriptDecoder;
import com.pcapplayer.icd.loading.JsonIcdLoader;
import com.pcapplayer.icd.model.IcdDefinition;
import com.pcapplayer.pcapProcessing.decode.Ipv4Packet;
import com.pcapplayer.pcapProcessing.extract.CachingExtractor;
import com.pcapplayer.pcapProcessing.extract.ExtractionFilter;
import com.pcapplayer.pcapProcessing.script.ReplayScript;
import com.pcapplayer.persistence.FileCache;
import com.pcapplayer.recordManagement.model.Category;
import com.pcapplayer.recordManagement.model.PcapFile;
import com.pcapplayer.recordManagement.model.Record;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static com.pcapplayer.recordManagement.service.CatalogSupport.storage;

/**
 * Decodes records' messages with an ICD: to check an ICD against real traffic (debug endpoint), and to find
 * which ICD a record follows.
 */
public class RecordDecodeService {

    /** Records to find the ICD of; with {@code apply} the ICD found is saved as the record's own. */
    public record DetectRequest(List<String> recordIds, boolean apply) {
    }

    /**
     * What detection found for one record.
     *
     * @param applied true when the ICD found was saved on the record
     */
    public record RecordDetection(String recordId, String recordName, IcdDetector.Detection detection, boolean applied) {
    }

    private static final int DEFAULT_LIMIT = 100;
    private static final int MAX_LIMIT = 10_000;

    private final CatalogSupport catalog;
    private final FileCache cache;
    private final CachingExtractor extractor;
    private final IcdService icds;

    RecordDecodeService(CatalogSupport catalog, FileCache cache, CachingExtractor extractor, IcdService icds) {
        this.catalog = catalog;
        this.cache = cache;
        this.extractor = extractor;
        this.icds = icds;
    }

    /**
     * @param limit  how many messages to return (default 100); counts and stats always cover the whole record
     * @param opcode return only this opcode (decimal or 0x hex); null for all
     * @param icdId  decode with this ICD instead of the record's (to try an ICD before mapping it)
     */
    public DecodeReport decode(String recordId, Integer limit, String opcode, String icdId) {
        Record record = catalog.requireRecord(recordId);
        Category category = catalog.requireCategory(record.categoryId());
        IcdDefinition icd = icdFor(record, category, icdId);
        Long opcodeFilter = parseOpcode(opcode);
        int messageLimit = limit == null ? DEFAULT_LIMIT : Math.max(0, Math.min(limit, MAX_LIMIT));

        ReplayScript script = scriptOf(record, category, record.startUs(), record.endUs());
        MessageCountAnalyzer counts = new MessageCountAnalyzer();
        CollectingAnalyzer collected = new CollectingAnalyzer(messageLimit, opcodeFilter);
        DecodeStats stats = ScriptDecoder.decode(script, TimeUnit.MICROSECONDS.toNanos(record.startUs()), icd, counts, collected);
        return DecodeReport.of(icd.id(), script.steps().size(), stats, counts, collected);
    }

    /**
     * Finds the ICD each record's messages follow by decoding it with every ICD ({@link IcdDetector}).
     * With {@code apply}, records where one was found get it as their own ICD.
     */
    public List<RecordDetection> detect(DetectRequest request) {
        List<String> recordIds = request.recordIds() == null ? List.of() : request.recordIds().stream().distinct().toList();
        if (recordIds.isEmpty()) throw ApiException.unprocessable("RECORDS_REQUIRED", "Choose at least one record");
        List<IcdDefinition> all = icds.definitions();
        if (all.isEmpty()) throw ApiException.unprocessable("NO_ICDS", "There are no ICDs to try");
        List<RecordDetection> results = new ArrayList<>();
        Map<String, String> found = new LinkedHashMap<>();

        for (String recordId : recordIds) {
            Record record = catalog.requireRecord(recordId);
            Category category = catalog.requireCategory(record.categoryId());
            ReplayScript script = scriptOf(record, category, record.startUs(), record.endUs());
            IcdDetector.Detection detection = IcdDetector.detect(script, TimeUnit.MICROSECONDS.toNanos(record.startUs()), all);
            if (detection.best() != null) found.put(recordId, detection.best().icdId());
            results.add(new RecordDetection(recordId, record.name(), detection, false));
        }
        if (!request.apply() || found.isEmpty()) return results;

        catalog.mutate(() -> icds.applyIcds(found));
        return results.stream().map(result -> new RecordDetection(result.recordId(), result.recordName(), result.detection(),
                found.containsKey(result.recordId()))).toList();
    }

    private IcdDefinition icdFor(Record record, Category category, String requestedId) {
        String id = Strings.isBlank(requestedId) ? record.effectiveIcdId(category) : requestedId.trim();
        if (id == null) throw ApiException.unprocessable("NO_ICD", Map.of("category", category.name()), "The category has no ICD");

        return icds.require(id);
    }

    private static Long parseOpcode(String opcode) {
        if (Strings.isBlank(opcode)) return null;

        Long value = JsonIcdLoader.parseNumber(opcode);
        if (value == null) throw ApiException.badRequest("INVALID_OPCODE", "opcode must be a number (decimal or 0x hex)");
        return value;
    }

    /**
     * The record's script between {@code startUs} and {@code endUs} (epoch µs, inside the record's range), built
     * like playback builds it and from the same cache. With the record's own range it is exactly what plays.
     */
    ReplayScript scriptOf(Record record, Category category, long startUs, long endUs) {
        PcapFile file = catalog.requireFile(record.fileId());

        try {
            Path path = cache.get(file.objectKey());
            Integer ip = record.ip() == null ? null : Ipv4Packet.parseIp(record.ip());
            ExtractionFilter filter = ExtractionFilter.ofMicros(category.mode(), record.ports(), ip, startUs, endUs);
            return extractor.extract(file.sha256(), path, filter).script();
        } catch (IOException e) {
            throw storage(e, "Cannot read the record's pcap");
        }
    }
}
