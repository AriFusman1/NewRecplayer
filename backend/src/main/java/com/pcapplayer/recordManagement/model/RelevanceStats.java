package com.pcapplayer.recordManagement.model;

import java.util.List;
import java.util.Objects;

/**
 * The parts of a record that hold relevant data (messages that are not keep-alives of its ICD), stored with the
 * record so event suggestions need not decode every record each time. Valid while the record's ICD, the ICD's
 * keep-alive types, the record's range and the split settings are the same; otherwise it is found again.
 *
 * @param keepAliveOpcodes the ICD's keep-alive types it was split by, sorted
 * @param gapNanos         relevant messages closer than this formed one part
 * @param marginNanos      added on both sides of each part
 * @param parts            the parts, epoch µs, in time order
 * @param computedAtMs     when it was found
 */
public record RelevanceStats(String icdId, List<Long> keepAliveOpcodes, long startUs, long endUs, long gapNanos, long marginNanos,
                             List<Span> parts, long computedAtMs) {

    /** One part, epoch µs. */
    public record Span(long startUs, long endUs, int relevantCount) {
    }

    public RelevanceStats {
        keepAliveOpcodes = keepAliveOpcodes == null ? List.of() : List.copyOf(keepAliveOpcodes);
        parts = parts == null ? List.of() : List.copyOf(parts);
    }

    /** True when these parts still describe the record split this way. */
    public boolean matches(String icdId, List<Long> keepAliveOpcodes, long startUs, long endUs, long gapNanos, long marginNanos) {
        return Objects.equals(this.icdId, icdId) && this.keepAliveOpcodes.equals(keepAliveOpcodes) && this.startUs == startUs
                && this.endUs == endUs && this.gapNanos == gapNanos && this.marginNanos == marginNanos;
    }
}
