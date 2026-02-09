package com.imperialarchitects.mccreateshader.threading;

/**
 * Quality of Service levels for thread scheduling.
 * On Apple Silicon, higher QoS threads are preferentially scheduled on P-cores,
 * while lower QoS threads tend to run on E-cores.
 */
public enum ThreadQoS {

    /**
     * Render thread and time-critical tasks.
     * Apple Silicon: targets P-cores.
     */
    RENDER(Thread.MAX_PRIORITY, "Render"),

    /**
     * Chunk building and terrain generation.
     * Apple Silicon: targets P-cores (high throughput needed).
     */
    CHUNK_BUILD(Thread.NORM_PRIORITY + 2, "ChunkBuild"),

    /**
     * I/O operations (chunk load/save, resource loading).
     * Apple Silicon: targets E-cores (I/O bound, low CPU intensity).
     */
    IO(Thread.NORM_PRIORITY - 1, "IO"),

    /**
     * Background maintenance tasks (GC hints, stats collection).
     * Apple Silicon: targets E-cores.
     */
    BACKGROUND(Thread.MIN_PRIORITY + 1, "Background");

    private final int threadPriority;
    private final String label;

    ThreadQoS(int threadPriority, String label) {
        this.threadPriority = threadPriority;
        this.label = label;
    }

    public int getThreadPriority() {
        return threadPriority;
    }

    public String getLabel() {
        return label;
    }
}
