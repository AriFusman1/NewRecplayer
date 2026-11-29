package com.pcapplayer.recordManagement.model;

import java.util.List;

/**
 * A replayable slice of a pcap file.
 *
 * @param ip      optional IPv4 filter (same endpoint as the ports), null = all IPs
 * @param startUs range start, epoch µs (inclusive)
 * @param endUs   range end, epoch µs (inclusive)
 * @param tagging message statistics and matched rules from auto-tagging; null for records made by hand
 * @param icdId   the ICD of this record's messages; null = its category's ICD (records saved before this
 *                field existed load with null)
 */
public record Record(String id, String fileId, String name, String description, String categoryId,
                     List<String> tagIds, List<Integer> ports, String ip, long startUs, long endUs,
                     RecordStats stats, String createdBy, long createdAtMs, long updatedAtMs,
                     TaggingStats tagging, String icdId) {

    public Record withCategory(String newCategoryId) {
        return new Record(id, fileId, name, description, newCategoryId, tagIds, ports, ip, startUs, endUs, stats,
                createdBy, createdAtMs, System.currentTimeMillis(), tagging, icdId);
    }

    public Record withTags(List<String> tags) {
        return new Record(id, fileId, name, description, categoryId, tags, ports, ip, startUs, endUs, stats,
                createdBy, createdAtMs, System.currentTimeMillis(), tagging, icdId);
    }

    public Record withTagging(TaggingStats newTagging, List<String> tags) {
        return new Record(id, fileId, name, description, categoryId, tags, ports, ip, startUs, endUs, stats,
                createdBy, createdAtMs, System.currentTimeMillis(), newTagging, icdId);
    }

    /** @param newIcdId null = use the category's ICD */
    public Record withIcd(String newIcdId) {
        return new Record(id, fileId, name, description, categoryId, tagIds, ports, ip, startUs, endUs, stats,
                createdBy, createdAtMs, System.currentTimeMillis(), tagging, newIcdId);
    }

    /** The ICD this record's messages follow: its own, else its category's; null when neither has one. */
    public String effectiveIcdId(Category category) {
        if (icdId != null) return icdId;
        return category == null ? null : category.icdId();
    }
}
