package com.pcapplayer.sensorTimeline;

import com.pcapplayer.errorHandling.ApiException;

/**
 * A graph's time range split into equal bins: epoch µs, both ends inclusive.
 *
 * @param count how many bins
 * @param binUs each bin's length (the last one may end past {@code toUs})
 */
record TimeBins(long fromUs, long toUs, int count, long binUs) {

    static final int DEFAULT_COUNT = 300;
    static final int MAX_COUNT = 2000;

    /**
     * Checks the request's range and bin count.
     *
     * @param count null = {@value #DEFAULT_COUNT}
     */
    static TimeBins of(Long fromUs, Long toUs, Integer count) {
        if (fromUs == null || toUs == null || fromUs >= toUs) {
            throw ApiException.badRequest("INVALID_RANGE", "The range needs a start before its end");
        }
        int bins = count == null ? DEFAULT_COUNT : count;
        if (bins < 1 || bins > MAX_COUNT) throw ApiException.badRequest("INVALID_BINS", "Bins must be between 1 and " + MAX_COUNT);
        return new TimeBins(fromUs, toUs, bins, Math.max(1, (toUs - fromUs + bins) / bins));
    }

    /** The bin a moment falls in, or -1 outside the range. */
    int indexOf(long timeUs) {
        if (timeUs < fromUs || timeUs > toUs) return -1;
        return (int) Math.min(count - 1, (timeUs - fromUs) / binUs);
    }
}
