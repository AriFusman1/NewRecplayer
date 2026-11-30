package com.pcapplayer.autotag.job;

/**
 * The time range an {@link EJobPurpose#EVENT_SCAN} job looks for relevant data in.
 *
 * @param fromUs start, epoch µs (inclusive)
 * @param toUs   end, epoch µs (inclusive)
 */
public record EventScan(long fromUs, long toUs) {
}
