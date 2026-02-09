package com.imperialarchitects.mccreateshader.optimization.memory;

import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Interns BakedQuad vertex data arrays so that identical quads share
 * the same int[] instance. Each BakedQuad stores a 32-int array (128 bytes).
 * Many quads across different models have identical vertex data.
 *
 * The intern map is cleared on resource reload to prevent stale references.
 */
public final class QuadDeduplicator {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final ConcurrentHashMap<IntArrayKey, int[]> INTERN_MAP = new ConcurrentHashMap<>();
    private static long deduplicatedCount = 0;
    private static long totalCount = 0;

    private QuadDeduplicator() {}

    /**
     * Intern a vertex data array. If an identical array is already interned,
     * returns the existing one (saving the new array's memory).
     */
    public static int[] intern(int[] vertices) {
        if (vertices == null || vertices.length == 0) {
            return vertices;
        }
        totalCount++;
        IntArrayKey key = new IntArrayKey(vertices);
        int[] existing = INTERN_MAP.putIfAbsent(key, vertices);
        if (existing != null) {
            deduplicatedCount++;
            return existing;
        }
        return vertices;
    }

    /**
     * Clear the intern map. Should be called on resource reload.
     */
    public static void clear() {
        long uniqueCount = INTERN_MAP.size();
        if (totalCount > 0) {
            LOGGER.info("QuadDeduplicator: {} total quads, {} unique, {} deduplicated ({} bytes saved)",
                    totalCount, uniqueCount, deduplicatedCount,
                    deduplicatedCount * 128); // 32 ints * 4 bytes
        }
        INTERN_MAP.clear();
        deduplicatedCount = 0;
        totalCount = 0;
    }

    /**
     * Wrapper for int[] that provides content-based equals/hashCode.
     */
    private static final class IntArrayKey {
        private final int[] array;
        private final int hash;

        IntArrayKey(int[] array) {
            this.array = array;
            this.hash = Arrays.hashCode(array);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) return true;
            if (!(obj instanceof IntArrayKey other)) return false;
            return hash == other.hash && Arrays.equals(array, other.array);
        }
    }
}
