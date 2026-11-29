package com.pcapplayer.recordManagement.model;

import java.util.List;

/**
 * Something that happened once and was recorded by several sources at the same time (for example several
 * sensors that saw the same rocket): a time range and the records holding relevant data from it.
 *
 * @param fromUs    start of the event, epoch µs (inclusive)
 * @param toUs      end of the event, epoch µs (inclusive)
 * @param recordIds the records of the event, in the order they were added
 */
public record Event(String id, String name, String description, long fromUs, long toUs, List<String> recordIds,
                    String createdBy, long createdAtMs, long updatedAtMs) {

    public Event {
        recordIds = recordIds == null ? List.of() : List.copyOf(recordIds);
    }
}
