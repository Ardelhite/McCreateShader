package com.imperialarchitects.mccreateshader.optimization.fps;

/**
 * Tracks frame times with a rolling window for performance monitoring.
 * Provides average, min, max, and percentile frame time statistics.
 */
public final class FrameTimeTracker {

    private static final int WINDOW_SIZE = 120; // ~2 seconds at 60fps

    private final long[] frameTimes = new long[WINDOW_SIZE];
    private int index = 0;
    private int count = 0;
    private long lastFrameStart = 0;

    /**
     * Call at the start of each frame to record frame time.
     */
    public void beginFrame() {
        long now = System.nanoTime();
        if (lastFrameStart > 0) {
            long frameTime = now - lastFrameStart;
            frameTimes[index] = frameTime;
            index = (index + 1) % WINDOW_SIZE;
            if (count < WINDOW_SIZE) count++;
        }
        lastFrameStart = now;
    }

    /**
     * @return average frame time in milliseconds over the rolling window
     */
    public double getAverageMs() {
        if (count == 0) return 0;
        long sum = 0;
        for (int i = 0; i < count; i++) {
            sum += frameTimes[i];
        }
        return (sum / (double) count) / 1_000_000.0;
    }

    /**
     * @return estimated FPS based on average frame time
     */
    public double getAverageFps() {
        double avgMs = getAverageMs();
        return avgMs > 0 ? 1000.0 / avgMs : 0;
    }

    /**
     * @return minimum frame time in ms over the rolling window
     */
    public double getMinMs() {
        if (count == 0) return 0;
        long min = Long.MAX_VALUE;
        for (int i = 0; i < count; i++) {
            min = Math.min(min, frameTimes[i]);
        }
        return min / 1_000_000.0;
    }

    /**
     * @return maximum frame time in ms over the rolling window (worst frame)
     */
    public double getMaxMs() {
        if (count == 0) return 0;
        long max = 0;
        for (int i = 0; i < count; i++) {
            max = Math.max(max, frameTimes[i]);
        }
        return max / 1_000_000.0;
    }

    /**
     * @return 99th percentile frame time in ms (1% worst frames)
     */
    public double get99thPercentileMs() {
        if (count < 10) return getMaxMs();
        long[] sorted = new long[count];
        System.arraycopy(frameTimes, 0, sorted, 0, count);
        java.util.Arrays.sort(sorted);
        int idx = (int) (count * 0.99);
        return sorted[Math.min(idx, count - 1)] / 1_000_000.0;
    }

    public int getSampleCount() {
        return count;
    }
}
