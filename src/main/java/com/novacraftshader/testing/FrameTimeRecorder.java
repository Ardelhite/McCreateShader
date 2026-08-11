package com.novacraftshader.testing;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Records how long each frame took, for the benchmark command.
 *
 * <p>This exists because the Metal plan's whole premise is a performance claim,
 * and a performance claim without a baseline is a hope. The plan (section 10)
 * names the numbers that decide it: average FPS, 1% low, frame time percentiles,
 * hitch count. This is the thing that produces them.
 *
 * <p>Fed from {@link FrameCounter}'s frame hook on the render thread. Recording
 * costs one {@code System.nanoTime()} and one array store per frame while
 * active, and a single volatile read per frame while idle -- cheap enough that
 * the recorder itself does not disturb what it measures.
 */
public final class FrameTimeRecorder {

    /** A frame longer than this is a visible stutter, not variance. */
    private static final long HITCH_NANOS = 50_000_000L;

    /** Ample for minutes of recording; the benchmark command runs seconds. */
    private static final int MAX_SAMPLES = 100_000;

    private static volatile boolean recording;
    private static long previousFrameNanos;
    private static long[] samples = new long[0];
    private static int sampleCount;

    private FrameTimeRecorder() {}

    /** Called by {@link FrameCounter} once per rendered frame, render thread. */
    static void onFrame() {
        if (!recording) {
            return;
        }
        long now = System.nanoTime();
        if (previousFrameNanos != 0 && sampleCount < samples.length) {
            samples[sampleCount++] = now - previousFrameNanos;
        }
        previousFrameNanos = now;
    }

    /** Begin recording. Any previous samples are discarded. */
    public static synchronized void start() {
        samples = new long[MAX_SAMPLES];
        sampleCount = 0;
        previousFrameNanos = 0;
        recording = true;
    }

    /**
     * Stop recording and report.
     *
     * @return the statistics, or null if fewer than two frames were seen
     */
    public static synchronized Map<String, Object> stop() {
        recording = false;
        int count = sampleCount;
        if (count < 2) {
            return null;
        }

        long[] taken = Arrays.copyOf(samples, count);
        samples = new long[0];

        long total = 0;
        int hitches = 0;
        for (long nanos : taken) {
            total += nanos;
            if (nanos >= HITCH_NANOS) {
                hitches++;
            }
        }

        long[] sorted = taken.clone();
        Arrays.sort(sorted);

        // 1% low as benchmarks report it: the average frame rate over the
        // slowest 1% of frames. One stutter a second ruins play at any average,
        // and this is the number that says so.
        int worstCount = Math.max(1, count / 100);
        long worstTotal = 0;
        for (int i = sorted.length - worstCount; i < sorted.length; i++) {
            worstTotal += sorted[i];
        }

        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("frames", count);
        stats.put("seconds", round2(total / 1e9));
        stats.put("avgFps", round2(count / (total / 1e9)));
        stats.put("onePercentLowFps", round2(worstCount / (worstTotal / 1e9)));
        stats.put("frameMsP50", round3(percentile(sorted, 0.50) / 1e6));
        stats.put("frameMsP95", round3(percentile(sorted, 0.95) / 1e6));
        stats.put("frameMsP99", round3(percentile(sorted, 0.99) / 1e6));
        stats.put("frameMsMax", round3(sorted[sorted.length - 1] / 1e6));
        stats.put("hitchesOver50ms", hitches);
        return stats;
    }

    private static long percentile(long[] sorted, double fraction) {
        int index = (int) Math.ceil(fraction * sorted.length) - 1;
        return sorted[Math.max(0, Math.min(index, sorted.length - 1))];
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private static double round3(double value) {
        return Math.round(value * 1000.0) / 1000.0;
    }
}
