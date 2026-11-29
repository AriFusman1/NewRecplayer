package com.pcapplayer.autotag.rules;

import java.util.List;

/**
 * A stretch of a file where messages counted for matched rules: from the first such message to the last, with no
 * pause longer than the run's gap. Capture times in epoch nanos (both inclusive).
 *
 * @param rules the matched rules with a counted message in this stretch, in rule order
 */
public record MatchRange(long startNanos, long endNanos, List<String> rules) {
}
