package com.pcapplayer.recordManagement.model;

import java.util.Objects;

/**
 * A record's distinct track count, stored with the record, and what it was counted by. It is valid while the
 * record's ICD, the ICD's track field and the record's range are the same; otherwise it is counted again.
 *
 * @param count       distinct values of the track ID field over the record's range
 * @param countedAtMs when it was counted
 */
public record TrackStats(String icdId, long opcode, String path, long startUs, long endUs, int count, long countedAtMs) {

    /** True when this count still describes the record counted with this ICD and track field. */
    public boolean matches(String icdId, long opcode, String path, long startUs, long endUs) {
        return Objects.equals(this.icdId, icdId) && this.opcode == opcode && Objects.equals(this.path, path)
                && this.startUs == startUs && this.endUs == endUs;
    }
}
