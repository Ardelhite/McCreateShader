package com.novacraft.client.platform;

import com.novacraft.core.util.PlatformDetector;
import com.novacraft.core.util.ThreadQoS;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

/**
 * Apple Silicon P/E core scheduling hints.
 * Uses thread priority to influence macOS scheduler core assignment:
 * - High priority threads → scheduled on P-cores (high performance)
 * - Low priority threads → scheduled on E-cores (power efficient)
 *
 * On non-Apple Silicon platforms, still applies thread priority
 * for general scheduling benefit.
 */
public final class AppleSiliconScheduler {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static boolean initialized = false;

    private AppleSiliconScheduler() {}

    public static void initialize() {
        if (initialized) return;
        initialized = true;

        if (PlatformDetector.isAppleSilicon()) {
            LOGGER.info("Apple Silicon scheduler active: P-cores={}, E-cores={}",
                    PlatformDetector.getPerformanceCores(),
                    PlatformDetector.getEfficiencyCores());
        } else {
            LOGGER.debug("Apple Silicon scheduler: not on Apple Silicon, using standard thread priorities");
        }
    }

    /**
     * Apply QoS scheduling hints to the current thread.
     * On Apple Silicon, this influences P/E core assignment via thread priority.
     */
    public static void applyQoS(ThreadQoS qos) {
        Thread current = Thread.currentThread();
        try {
            current.setPriority(qos.getThreadPriority());
        } catch (SecurityException e) {
            LOGGER.debug("Cannot set thread priority for QoS {}: {}", qos, e.getMessage());
        }
    }

    /**
     * Apply QoS scheduling hints to a specific thread.
     */
    public static void applyQoS(Thread thread, ThreadQoS qos) {
        try {
            thread.setPriority(qos.getThreadPriority());
        } catch (SecurityException e) {
            LOGGER.debug("Cannot set thread priority for QoS {}: {}", qos, e.getMessage());
        }
    }

    /**
     * Calculate optimal render thread count based on platform.
     * Apple Silicon: P-cores - 1 (reserve one P-core for main/render thread)
     * Other: availableProcessors - 2
     */
    public static int getOptimalRenderThreads() {
        if (PlatformDetector.isAppleSilicon()) {
            int pCores = PlatformDetector.getPerformanceCores();
            return Math.max(1, pCores - 1);
        }
        return Math.max(1, Runtime.getRuntime().availableProcessors() - 2);
    }

    /**
     * Calculate optimal I/O thread count based on platform.
     * Apple Silicon: E-core count (I/O tasks are power-efficient workloads)
     * Other: min(4, availableProcessors / 2)
     */
    public static int getOptimalIOThreads() {
        if (PlatformDetector.isAppleSilicon()) {
            int eCores = PlatformDetector.getEfficiencyCores();
            return Math.max(2, eCores);
        }
        return Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors() / 2));
    }
}
