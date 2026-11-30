package com.pcapplayer.autotag.job;

import java.util.concurrent.TimeUnit;

/**
 * "Cut by the rule's matches": each stretch of a matched file where its rules matched is saved as its own record,
 * from {@code beforeSeconds} before the stretch's first counted message to {@code afterSeconds} after its last.
 * Counted messages closer than {@code gapSeconds} are one stretch; stretches whose margins overlap become one record.
 */
public record MatchRanges(double beforeSeconds, double afterSeconds, double gapSeconds) {

    /** The largest margin or gap accepted (one hour). */
    public static final double MAX_SECONDS = 3600;

    /** Margins from 0 to {@link #MAX_SECONDS}; a gap above 0 up to it. */
    public boolean valid() {
        return inRange(beforeSeconds) && inRange(afterSeconds) && inRange(gapSeconds) && gapSeconds > 0;
    }

    public long beforeNanos() {
        return nanos(beforeSeconds);
    }

    public long afterNanos() {
        return nanos(afterSeconds);
    }

    public long gapNanos() {
        return nanos(gapSeconds);
    }

    private static boolean inRange(double seconds) {
        return Double.isFinite(seconds) && seconds >= 0 && seconds <= MAX_SECONDS;
    }

    private static long nanos(double seconds) {
        return Math.round(seconds * TimeUnit.SECONDS.toNanos(1));
    }
}
