package com.pcapplayer.icd.analysis;

import com.pcapplayer.icd.decode.ScriptDecoder;
import com.pcapplayer.icd.model.IcdDefinition;
import com.pcapplayer.pcapProcessing.script.ReplayScript;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;

/**
 * Finds which ICD a recording's messages follow: decodes the script with every ICD and keeps the one that
 * explains the most bytes.
 * <p>
 * With the wrong ICD the header is read at the wrong place, so lengths are impossible and opcodes unknown:
 * almost nothing decodes. The score is the share of the script's bytes that decoded into whole messages.
 * An ICD is chosen only when it scores at least {@link #MIN_SCORE} on at least {@link #MIN_MESSAGES}
 * messages, so a handful of lucky bytes never decides.
 */
public final class IcdDetector {

    /** Share of the bytes that must decode. */
    public static final double MIN_SCORE = 0.9;
    /** Messages that must decode. */
    public static final long MIN_MESSAGES = 3;

    /** How well one ICD explains the recording. */
    public record Candidate(String icdId, String icdName, double score, long messages) {
    }

    /**
     * @param best       the chosen ICD, or null when none is good enough
     * @param candidates every ICD tried, best first
     */
    public record Detection(Candidate best, List<Candidate> candidates) {
    }

    private IcdDetector() {
    }

    /** @param rangeStartNanos epoch nanos of the script's offset 0 */
    public static Detection detect(ReplayScript script, long rangeStartNanos, Collection<IcdDefinition> icds) {
        long totalBytes = script.totalBytes();
        List<Candidate> candidates = new ArrayList<>();

        for (IcdDefinition icd : icds) {
            DecodedBytesAnalyzer decoded = new DecodedBytesAnalyzer();
            ScriptDecoder.decode(script, rangeStartNanos, icd, decoded);
            double score = totalBytes == 0 ? 0 : (double) decoded.bytes() / totalBytes;
            candidates.add(new Candidate(icd.id(), icd.name(), Math.min(1, score), decoded.messages()));
        }
        candidates.sort(Comparator.comparingDouble(Candidate::score).reversed()
                .thenComparing(Comparator.comparingLong(Candidate::messages).reversed()));
        Candidate best = candidates.isEmpty() ? null : candidates.get(0);
        boolean goodEnough = best != null && best.score() >= MIN_SCORE && best.messages() >= MIN_MESSAGES;
        return new Detection(goodEnough ? best : null, candidates);
    }
}
