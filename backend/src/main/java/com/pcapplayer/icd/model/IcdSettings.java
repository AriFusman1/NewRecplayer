package com.pcapplayer.icd.model;

import java.util.List;

/**
 * What the user sets per ICD, beside the definition itself.
 *
 * @param defaultHost      the service host records of this ICD are played to by default, or null
 * @param defaultPort      the default port (TCP_CLIENT: the port to listen on), or null
 * @param keepAliveOpcodes message types that carry no information (heartbeats, keep-alives): a record whose
 *                         messages in a time range are all of these types has no relevant data there
 * @param trackOpcode      the message type that reports tracks, or null when tracks are not counted
 * @param trackIdPath      the field of that message that identifies a track, as in the ICD tree (for example
 *                         {@code targets[*].targetId}); a record's track count is the number of distinct values
 */
public record IcdSettings(String icdId, String defaultHost, Integer defaultPort, List<Long> keepAliveOpcodes, Long trackOpcode,
                          String trackIdPath) {

    public IcdSettings {
        keepAliveOpcodes = keepAliveOpcodes == null ? List.of() : List.copyOf(keepAliveOpcodes);
    }

    /** No defaults, no keep-alive types, no track field. */
    public static IcdSettings empty(String icdId) {
        return new IcdSettings(icdId, null, null, List.of(), null, null);
    }

    /** True when a track ID field is set. */
    public boolean countsTracks() {
        return trackOpcode != null && trackIdPath != null;
    }
}
