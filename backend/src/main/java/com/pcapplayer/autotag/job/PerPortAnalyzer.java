package com.pcapplayer.autotag.job;

import com.pcapplayer.autotag.rules.RuleMatchAnalyzer;
import com.pcapplayer.autotag.rules.RuleOutcome;
import com.pcapplayer.icd.analysis.ActivityAnalyzer;
import com.pcapplayer.icd.analysis.MessageAnalyzer;
import com.pcapplayer.icd.decode.DecodeStats;
import com.pcapplayer.icd.decode.DecodedMessage;
import com.pcapplayer.pcapProcessing.script.EConnectionMode;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Supplier;

/**
 * "One record per port": the rules and the activity, evaluated separately for each service port (the port the
 * connection mode plays), so each port's records start and end with its own salvos and get its own tags.
 */
final class PerPortAnalyzer implements MessageAnalyzer {

    /** One port's analyzers. */
    record PortAnalyzers(RuleMatchAnalyzer rules, ActivityAnalyzer activity) {
    }

    private final EConnectionMode mode;
    private final Supplier<PortAnalyzers> factory;
    private final Map<Integer, PortAnalyzers> byPort = new TreeMap<>();

    /** @param factory a fresh pair of analyzers for a port seen for the first time */
    PerPortAnalyzer(EConnectionMode mode, Supplier<PortAnalyzers> factory) {
        this.mode = mode;
        this.factory = factory;
    }

    @Override
    public void onMessage(DecodedMessage message) {
        if (message.flow() == null) return;
        int port = mode.filterOnDestination() ? message.flow().dstPort() : message.flow().srcPort();
        PortAnalyzers analyzers = byPort.computeIfAbsent(port, key -> factory.get());
        analyzers.rules().onMessage(message);
        analyzers.activity().onMessage(message);
    }

    @Override
    public void onEnd(DecodeStats stats) {
        byPort.values().forEach(analyzers -> analyzers.rules().onEnd(stats));
    }

    /** The ports with decoded messages, in port order, and their analyzers. */
    Map<Integer, PortAnalyzers> byPort() {
        return byPort;
    }

    /** The file's result: every rule matched on some port; the earliest first match of any port. */
    RuleOutcome combined() {
        Set<String> rules = new LinkedHashSet<>();
        long first = -1;

        for (PortAnalyzers analyzers : byPort.values()) {
            RuleOutcome outcome = analyzers.rules().outcome();
            if (!outcome.matched()) continue;
            rules.addAll(outcome.matchedRules());
            first = first < 0 ? outcome.firstMatchNanos() : Math.min(first, outcome.firstMatchNanos());
        }
        return new RuleOutcome(new ArrayList<>(rules), first, List.of());
    }
}
