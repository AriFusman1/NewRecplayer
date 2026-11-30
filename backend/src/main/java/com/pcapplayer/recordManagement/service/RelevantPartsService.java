package com.pcapplayer.recordManagement.service;

import com.pcapplayer.common.Strings;
import com.pcapplayer.errorHandling.ApiException;
import com.pcapplayer.icd.analysis.IcdDetector;
import com.pcapplayer.icd.analysis.RelevanceAnalyzer;
import com.pcapplayer.icd.analysis.RelevantParts;
import com.pcapplayer.icd.decode.ScriptDecoder;
import com.pcapplayer.icd.model.IcdDefinition;
import com.pcapplayer.pcapProcessing.script.ReplayScript;
import com.pcapplayer.recordManagement.model.Category;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Finds the parts of an upload (or a stored file) that hold relevant data, before records are saved from it: the
 * draft's script is decoded with an ICD (the one asked for, else the category's, else the one that fits best) and
 * split with {@link RelevantParts} by the ICD's keep-alive types.
 */
public class RelevantPartsService {

    /** Default split: a part ends after 30 s without relevant data, and gets 5 s on each side. */
    static final double DEFAULT_GAP_SECONDS = 30;
    static final double DEFAULT_MARGIN_SECONDS = 5;

    /**
     * @param draft          what the records would be built from (upload or file, category, ports, IP, range)
     * @param icdId          the ICD to decode with; null = the category's, else detected
     * @param gapSeconds     relevant messages closer than this belong to one part (default 30)
     * @param marginSeconds  added on both sides of each part (default 5)
     * @param minSeconds     shorter parts are dropped (default 0)
     */
    public record Request(RecordService.Draft draft, String icdId, Double gapSeconds, Double marginSeconds, Double minSeconds) {
    }

    /** One part, epoch µs. */
    public record Part(long startUs, long endUs, int relevantCount) {
    }

    /**
     * @param icdDetected true when no ICD was given and the category has none
     * @param relevantCount relevant messages in the whole draft
     */
    public record Result(String icdId, boolean icdDetected, List<Part> parts, long relevantCount, long keepAliveCount) {
    }

    private final CatalogSupport catalog;
    private final RecordService records;
    private final IcdService icds;

    RelevantPartsService(CatalogSupport catalog, RecordService records, IcdService icds) {
        this.catalog = catalog;
        this.records = records;
        this.icds = icds;
    }

    public Result find(Request request) {
        RecordService.Draft draft = request.draft();
        if (draft == null || draft.categoryId() == null) throw ApiException.unprocessable("CATEGORY_REQUIRED", "Choose a category");
        if (draft.ports() == null || draft.ports().isEmpty()) throw ApiException.unprocessable("PORTS_REQUIRED", "Choose the ports");
        Category category = catalog.requireCategory(draft.categoryId());
        ReplayScript script = records.draftScript(draft);
        long startNanos = TimeUnit.MICROSECONDS.toNanos(draft.startUs());
        String icdId = Strings.blankToNull(request.icdId()) != null ? request.icdId().trim() : category.icdId();
        IcdDefinition icd = icdId == null ? null : icds.require(icdId);
        boolean detected = false;

        if (icd == null) {
            IcdDetector.Detection detection = IcdDetector.detect(script, startNanos, icds.definitions());
            if (detection.best() == null) throw ApiException.unprocessable("NO_ICD_FITS", Map.of(), "No ICD decodes this recording");
            icd = icds.find(detection.best().icdId());
            detected = true;
        }
        RelevanceAnalyzer relevance = new RelevanceAnalyzer(new HashSet<>(icds.settingsOrEmpty(icd.id()).keepAliveOpcodes()));
        ScriptDecoder.decode(script, startNanos, icd, relevance);
        long endNanos = startNanos + script.durationNanos();
        List<Part> parts = relevance.parts(nanos(request.gapSeconds(), DEFAULT_GAP_SECONDS), nanos(request.marginSeconds(), DEFAULT_MARGIN_SECONDS),
                        nanos(request.minSeconds(), 0), startNanos, endNanos).stream()
                .map(part -> new Part(TimeUnit.NANOSECONDS.toMicros(part.startNanos()), TimeUnit.NANOSECONDS.toMicros(part.endNanos()), part.relevantCount()))
                .toList();
        return new Result(icd.id(), detected, parts, relevance.relevantCount(), relevance.keepAliveCount());
    }

    private static long nanos(Double seconds, double fallback) {
        double value = seconds == null || seconds < 0 ? fallback : seconds;
        return (long) (value * 1_000_000_000L);
    }
}
