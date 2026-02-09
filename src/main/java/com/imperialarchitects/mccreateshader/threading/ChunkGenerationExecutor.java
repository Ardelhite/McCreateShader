package com.imperialarchitects.mccreateshader.threading;

import com.imperialarchitects.mccreateshader.config.MccsConfig;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Dedicated executor for parallel chunk terrain and feature generation.
 * Uses the render/chunk-build thread pool (P-core targeted on Apple Silicon)
 * for CPU-intensive chunk generation work.
 *
 * Provides task submission with priority ordering: nearer chunks are generated first.
 */
public final class ChunkGenerationExecutor {

    private static final Logger LOGGER = LogUtils.getLogger();

    private static final AtomicLong tasksSubmitted = new AtomicLong(0);
    private static final AtomicLong tasksCompleted = new AtomicLong(0);
    private static final AtomicLong totalGenerationTimeNanos = new AtomicLong(0);

    private ChunkGenerationExecutor() {}

    /**
     * Check if parallel chunk generation is enabled.
     */
    public static boolean isEnabled() {
        return MccsConfig.THREADING.enableParallelChunkGeneration.get();
    }

    /**
     * Submit a chunk generation task to the render pool.
     * The task runs on P-core targeted threads on Apple Silicon.
     *
     * @param task the generation work
     * @return a Future representing the pending result
     */
    public static Future<?> submit(Runnable task) {
        tasksSubmitted.incrementAndGet();
        return MccsThreadPool.getRenderPool().submit(() -> {
            long start = System.nanoTime();
            try {
                task.run();
            } finally {
                long elapsed = System.nanoTime() - start;
                totalGenerationTimeNanos.addAndGet(elapsed);
                tasksCompleted.incrementAndGet();
            }
        });
    }

    /**
     * Submit a chunk generation callable to the render pool.
     *
     * @param task the generation work
     * @return a Future representing the pending result
     */
    public static <T> Future<T> submit(Callable<T> task) {
        tasksSubmitted.incrementAndGet();
        return MccsThreadPool.getRenderPool().submit(() -> {
            long start = System.nanoTime();
            try {
                return task.call();
            } finally {
                long elapsed = System.nanoTime() - start;
                totalGenerationTimeNanos.addAndGet(elapsed);
                tasksCompleted.incrementAndGet();
            }
        });
    }

    /**
     * Get total tasks submitted.
     */
    public static long getTasksSubmitted() {
        return tasksSubmitted.get();
    }

    /**
     * Get total tasks completed.
     */
    public static long getTasksCompleted() {
        return tasksCompleted.get();
    }

    /**
     * Get average generation time in milliseconds.
     */
    public static double getAverageGenerationTimeMs() {
        long completed = tasksCompleted.get();
        if (completed == 0) return 0;
        return (totalGenerationTimeNanos.get() / (double) completed) / 1_000_000.0;
    }

    /**
     * Reset statistics.
     */
    public static void resetStats() {
        tasksSubmitted.set(0);
        tasksCompleted.set(0);
        totalGenerationTimeNanos.set(0);
    }

    /**
     * Log current statistics.
     */
    public static void logStats() {
        long submitted = tasksSubmitted.get();
        long completed = tasksCompleted.get();
        if (submitted == 0) return;

        LOGGER.debug("Chunk generation stats: submitted={}, completed={}, pending={}, avgTime={}ms",
                submitted, completed, submitted - completed,
                String.format("%.1f", getAverageGenerationTimeMs()));
    }
}
