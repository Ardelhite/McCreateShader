package com.imperialarchitects.mccreateshader.apple;

import com.imperialarchitects.mccreateshader.core.PlatformDetector;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.io.BufferedReader;
import java.io.InputStreamReader;

/**
 * Extended Apple Silicon P/E core detection.
 * Provides detailed CPU topology information beyond PlatformDetector's basics.
 * Detects chip generation (M1/M2/M3/M4), L2 cache sizes, and core configuration.
 */
public final class PECoreDetector {

    private static final Logger LOGGER = LogUtils.getLogger();

    private static String chipBrand = "Unknown";
    private static int l2CacheSizeKB = -1;
    private static long memorySize = -1;
    private static boolean detected = false;

    private PECoreDetector() {}

    /**
     * Perform extended detection. Only useful on Apple Silicon.
     */
    public static void detect() {
        if (detected) return;
        detected = true;

        if (!PlatformDetector.isAppleSilicon()) {
            LOGGER.debug("PECoreDetector: skipping (not Apple Silicon)");
            return;
        }

        chipBrand = readSysctlString("machdep.cpu.brand_string");
        l2CacheSizeKB = readSysctlInt("hw.l2cachesize") / 1024;
        memorySize = readSysctlLong("hw.memsize");

        LOGGER.info("Apple Silicon details: chip='{}', L2={}KB, RAM={}GB, P-cores={}, E-cores={}",
                chipBrand,
                l2CacheSizeKB > 0 ? l2CacheSizeKB : "unknown",
                memorySize > 0 ? memorySize / (1024L * 1024L * 1024L) : "unknown",
                PlatformDetector.getPerformanceCores(),
                PlatformDetector.getEfficiencyCores());
    }

    /**
     * Get the chip brand string (e.g., "Apple M2 Pro").
     */
    public static String getChipBrand() {
        return chipBrand;
    }

    /**
     * Get L2 cache size in KB, or -1 if unknown.
     */
    public static int getL2CacheSizeKB() {
        return l2CacheSizeKB;
    }

    /**
     * Get total physical memory in bytes, or -1 if unknown.
     */
    public static long getMemorySize() {
        return memorySize;
    }

    /**
     * Estimate optimal chunk batch size based on cache and core configuration.
     * Larger L2 cache allows processing more chunks before eviction.
     */
    public static int getOptimalChunkBatchSize() {
        if (l2CacheSizeKB > 0) {
            // Each chunk section is roughly 16KB-64KB of vertex data
            // Target ~50% L2 utilization per core to leave room for other data
            int l2PerCoreMB = l2CacheSizeKB / 1024 / Math.max(1, PlatformDetector.getPerformanceCores());
            return Math.max(4, Math.min(32, l2PerCoreMB));
        }
        return 8; // Safe default
    }

    private static String readSysctlString(String key) {
        try {
            Process process = new ProcessBuilder("sysctl", "-n", key)
                    .redirectErrorStream(true)
                    .start();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
                String line = reader.readLine();
                process.waitFor();
                if (line != null && !line.isEmpty()) {
                    return line.trim();
                }
            }
        } catch (Exception e) {
            LOGGER.debug("Failed to read sysctl string '{}': {}", key, e.getMessage());
        }
        return "Unknown";
    }

    private static int readSysctlInt(String key) {
        try {
            Process process = new ProcessBuilder("sysctl", "-n", key)
                    .redirectErrorStream(true)
                    .start();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
                String line = reader.readLine();
                process.waitFor();
                if (line != null && !line.isEmpty()) {
                    return Integer.parseInt(line.trim());
                }
            }
        } catch (Exception e) {
            LOGGER.debug("Failed to read sysctl int '{}': {}", key, e.getMessage());
        }
        return -1;
    }

    private static long readSysctlLong(String key) {
        try {
            Process process = new ProcessBuilder("sysctl", "-n", key)
                    .redirectErrorStream(true)
                    .start();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
                String line = reader.readLine();
                process.waitFor();
                if (line != null && !line.isEmpty()) {
                    return Long.parseLong(line.trim());
                }
            }
        } catch (Exception e) {
            LOGGER.debug("Failed to read sysctl long '{}': {}", key, e.getMessage());
        }
        return -1;
    }
}
