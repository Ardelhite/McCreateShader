package com.novacraftshader.integration;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Cumulative CPU time of the mirror capture hooks, keyed by site. These run
 * on the game's render thread inside its GL path -- exactly where the FF
 * load test located ~300 ms/frame that the presenter's own stageMs proved
 * innocent of. Totals accumulate until a report drains them, so the reader
 * sees milliseconds since the last poll alongside the call count.
 */
public final class MirrorTiming {

    private static final Map<String, long[]> sites = new LinkedHashMap<>();

    private MirrorTiming() {}

    public static long begin() {
        return System.nanoTime();
    }

    public static void end(String site, long started) {
        long[] entry = sites.computeIfAbsent(site, k -> new long[2]);
        entry[0] += System.nanoTime() - started;
        entry[1]++;
    }

    /** {@code site -> "12.3ms / 456 calls"} since the last poll; resets. */
    public static Map<String, String> reportAndReset() {
        Map<String, String> report = new LinkedHashMap<>();
        for (Map.Entry<String, long[]> entry : sites.entrySet()) {
            report.put(entry.getKey(), String.format("%.2fms / %d calls",
                    entry.getValue()[0] / 1_000_000.0, entry.getValue()[1]));
            entry.getValue()[0] = 0;
            entry.getValue()[1] = 0;
        }
        return report;
    }
}
