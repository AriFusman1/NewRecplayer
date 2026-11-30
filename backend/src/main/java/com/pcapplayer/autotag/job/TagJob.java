package com.pcapplayer.autotag.job;

import com.pcapplayer.autotag.rules.TagRule;

import java.util.List;

/**
 * A tagging run, as stored ({@code tagjobs/{id}.json}) and shown.
 *
 * @param rules         a snapshot of the rules when the job was created: later edits do not change it
 * @param evaluateOnly  run everything but save nothing
 * @param failureReason why it FAILED ("interrupted" after a restart); null otherwise
 * @param inputs        the files, in order
 * @param results       one per processed file, in completion order
 * @param icdId         the category's ICD; for an event scan it may be null (each file's ICD is then detected)
 * @param purpose       auto-tagging, or an event scan (jobs stored before events existed load as TAG)
 * @param eventScan     the event's time range, for an event scan; null otherwise
 * @param ownerPod      with several pods, the pod that runs the job (its local files are there); null with one pod
 * @param relevantPartsOnly save each matched file as one record per part with relevant data (not keep-alives)
 * @param matchRanges   save each matched file as one record per stretch where its rules matched; null = no
 * @param perPort       a file with several ports: the rules and salvos are evaluated per port, one record (or one per
 *                      salvo) per port, each playing only that port
 */
public record TagJob(String id, String categoryId, String categoryName, String icdId, TagJobSource source, List<TagRule> rules,
                     boolean evaluateOnly, String createdBy, ETagJobStatus status, String failureReason,
                     int filesDone, long bytesTotal, long bytesDone, long createdAtMs, long startedAtMs, long endedAtMs,
                     List<JobInput> inputs, List<FileResult> results, EJobPurpose purpose, EventScan eventScan, String ownerPod,
                     boolean relevantPartsOnly, MatchRanges matchRanges, boolean perPort) {

    public TagJob {
        if (purpose == null) purpose = EJobPurpose.TAG;
    }

    public int filesTotal() {
        return inputs.size();
    }

    TagJob withStatus(ETagJobStatus newStatus, String reason, long startedMs, long endedMs) {
        return new TagJob(id, categoryId, categoryName, icdId, source, rules, evaluateOnly, createdBy, newStatus, reason,
                filesDone, bytesTotal, bytesDone, createdAtMs, startedMs, endedMs, inputs, results, purpose, eventScan, ownerPod,
                relevantPartsOnly, matchRanges, perPort);
    }

    TagJob withResults(int done, long doneBytes, List<FileResult> newResults) {
        return new TagJob(id, categoryId, categoryName, icdId, source, rules, evaluateOnly, createdBy, status, failureReason,
                done, bytesTotal, doneBytes, createdAtMs, startedAtMs, endedAtMs, inputs, newResults, purpose, eventScan, ownerPod,
                relevantPartsOnly, matchRanges, perPort);
    }
}
