package com.imperialarchitects.mccreateshader.optimization.loading;

import com.mojang.logging.LogUtils;
import net.minecraft.resources.ResourceLocation;
import org.slf4j.Logger;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Tracks model loading performance and access patterns.
 * Provides infrastructure for deferred/lazy model loading.
 *
 * Current Phase 3 capabilities:
 * - Model access tracking (which models are actually used at runtime)
 * - Reload timing profiling
 * - Statistics reporting
 *
 * Future phases will add:
 * - Lazy BakedModel wrappers (bake on first access)
 * - Priority-based model loading (common models first)
 */
public final class DynamicModelLoader {

    private static final Logger LOGGER = LogUtils.getLogger();

    private static final ConcurrentHashMap<ResourceLocation, AtomicInteger> accessCounts = new ConcurrentHashMap<>();
    private static final AtomicLong reloadStartNanos = new AtomicLong(0);
    private static volatile int totalModelsLoaded = 0;
    private static volatile int reloadCount = 0;

    private DynamicModelLoader() {}

    /**
     * Called when model resource reload starts.
     */
    public static void onReloadStart() {
        reloadStartNanos.set(System.nanoTime());
        reloadCount++;
        LOGGER.info("Model reload #{} starting...", reloadCount);
    }

    /**
     * Called when model resource reload completes.
     */
    public static void onReloadEnd(int modelCount) {
        long elapsed = System.nanoTime() - reloadStartNanos.get();
        totalModelsLoaded = modelCount;
        LOGGER.info("Model reload #{} complete: {} models loaded in {}ms",
                reloadCount, modelCount, elapsed / 1_000_000L);

        // Log top accessed models from previous session
        logTopAccessedModels();

        // Clear access tracking for new session
        accessCounts.clear();
    }

    /**
     * Record a model access (called from BlockModelShaper mixin).
     */
    public static void recordModelAccess(ResourceLocation location) {
        accessCounts.computeIfAbsent(location, k -> new AtomicInteger(0)).incrementAndGet();
    }

    /**
     * Get total number of unique models accessed since last reload.
     */
    public static int getUniqueModelsAccessed() {
        return accessCounts.size();
    }

    /**
     * Get total models loaded in last reload.
     */
    public static int getTotalModelsLoaded() {
        return totalModelsLoaded;
    }

    private static void logTopAccessedModels() {
        if (accessCounts.isEmpty()) return;

        int totalAccesses = accessCounts.values().stream().mapToInt(AtomicInteger::get).sum();
        LOGGER.debug("Model access stats: {} unique models accessed, {} total accesses",
                accessCounts.size(), totalAccesses);

        if (totalModelsLoaded > 0) {
            int unused = totalModelsLoaded - accessCounts.size();
            if (unused > 0) {
                LOGGER.debug("Potentially {} unused models loaded ({}% of total)",
                        unused, unused * 100 / totalModelsLoaded);
            }
        }
    }
}
