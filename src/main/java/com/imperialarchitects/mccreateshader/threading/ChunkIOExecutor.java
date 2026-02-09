package com.imperialarchitects.mccreateshader.threading;

import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Dedicated executor for parallel chunk I/O operations (load/save).
 * Uses the I/O thread pool (E-core targeted on Apple Silicon)
 * since I/O operations are latency-bound rather than compute-bound.
 *
 * Separating I/O from computation prevents disk-bound operations
 * from starving CPU-intensive chunk generation tasks.
 */
public final class ChunkIOExecutor {

    private static final Logger LOGGER = LogUtils.getLogger();

    private static final AtomicLong loadsSubmitted = new AtomicLong(0);
    private static final AtomicLong loadsCompleted = new AtomicLong(0);
    private static final AtomicLong savesSubmitted = new AtomicLong(0);
    private static final AtomicLong savesCompleted = new AtomicLong(0);
    private static final AtomicLong totalLoadTimeNanos = new AtomicLong(0);
    private static final AtomicLong totalSaveTimeNanos = new AtomicLong(0);

    private ChunkIOExecutor() {}

    /**
     * Submit a chunk load task to the I/O pool.
     * Runs on E-core targeted threads on Apple Silicon.
     */
    public static Future<?> submitLoad(Runnable task) {
        loadsSubmitted.incrementAndGet();
        return MccsThreadPool.getIOPool().submit(() -> {
            long start = System.nanoTime();
            try {
                task.run();
            } finally {
                long elapsed = System.nanoTime() - start;
                totalLoadTimeNanos.addAndGet(elapsed);
                loadsCompleted.incrementAndGet();
            }
        });
    }

    /**
     * Submit a chunk load callable to the I/O pool.
     */
    public static <T> Future<T> submitLoad(Callable<T> task) {
        loadsSubmitted.incrementAndGet();
        return MccsThreadPool.getIOPool().submit(() -> {
            long start = System.nanoTime();
            try {
                return task.call();
            } finally {
                long elapsed = System.nanoTime() - start;
                totalLoadTimeNanos.addAndGet(elapsed);
                loadsCompleted.incrementAndGet();
            }
        });
    }

    /**
     * Submit a chunk save task to the I/O pool.
     */
    public static Future<?> submitSave(Runnable task) {
        savesSubmitted.incrementAndGet();
        return MccsThreadPool.getIOPool().submit(() -> {
            long start = System.nanoTime();
            try {
                task.run();
            } finally {
                long elapsed = System.nanoTime() - start;
                totalSaveTimeNanos.addAndGet(elapsed);
                savesCompleted.incrementAndGet();
            }
        });
    }

    /**
     * Get average load time in milliseconds.
     */
    public static double getAverageLoadTimeMs() {
        long completed = loadsCompleted.get();
        if (completed == 0) return 0;
        return (totalLoadTimeNanos.get() / (double) completed) / 1_000_000.0;
    }

    /**
     * Get average save time in milliseconds.
     */
    public static double getAverageSaveTimeMs() {
        long completed = savesCompleted.get();
        if (completed == 0) return 0;
        return (totalSaveTimeNanos.get() / (double) completed) / 1_000_000.0;
    }

    /**
     * Get total pending I/O operations.
     */
    public static long getPendingOperations() {
        return (loadsSubmitted.get() - loadsCompleted.get())
                + (savesSubmitted.get() - savesCompleted.get());
    }

    /**
     * Reset statistics.
     */
    public static void resetStats() {
        loadsSubmitted.set(0);
        loadsCompleted.set(0);
        savesSubmitted.set(0);
        savesCompleted.set(0);
        totalLoadTimeNanos.set(0);
        totalSaveTimeNanos.set(0);
    }

    /**
     * Log current statistics.
     */
    public static void logStats() {
        long loads = loadsCompleted.get();
        long saves = savesCompleted.get();
        if (loads == 0 && saves == 0) return;

        LOGGER.debug("Chunk I/O stats: loads={} (avg {}ms), saves={} (avg {}ms), pending={}",
                loads, String.format("%.1f", getAverageLoadTimeMs()),
                saves, String.format("%.1f", getAverageSaveTimeMs()),
                getPendingOperations());
    }
}
