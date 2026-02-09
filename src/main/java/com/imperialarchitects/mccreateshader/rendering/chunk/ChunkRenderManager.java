package com.imperialarchitects.mccreateshader.rendering.chunk;

import com.imperialarchitects.mccreateshader.rendering.gl.GlBufferArena;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.util.Collection;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Central manager for chunk rendering optimization.
 * Coordinates RenderSections and RenderRegions, manages GPU buffer allocation,
 * and provides statistics for monitoring rendering performance.
 *
 * This manager implements the region-based batching strategy:
 * 1. Sections are grouped into regions (8x4x8 = 256 sections per region)
 * 2. Each region uses a shared GPU buffer (GlBufferArena)
 * 3. Visible sections within a region are drawn with a single multi-draw call
 * 4. This reduces draw calls by up to 256x compared to per-section rendering
 */
public final class ChunkRenderManager {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** Singleton instance. */
    private static final ChunkRenderManager INSTANCE = new ChunkRenderManager();

    /** Active render regions, keyed by packed region coordinates. */
    private final ConcurrentHashMap<Long, RenderRegion> regions = new ConcurrentHashMap<>();

    /** Active render sections, keyed by packed section coordinates. */
    private final ConcurrentHashMap<Long, RenderSection> sections = new ConcurrentHashMap<>();

    /** GPU buffer arena for terrain vertex data. */
    private GlBufferArena terrainArena;

    // Statistics
    private final AtomicInteger visibleSections = new AtomicInteger(0);
    private final AtomicInteger visibleRegions = new AtomicInteger(0);
    private final AtomicInteger drawCalls = new AtomicInteger(0);
    private final AtomicInteger drawCallsSaved = new AtomicInteger(0);
    private final AtomicLong verticesRendered = new AtomicLong(0);
    private final AtomicInteger dirtyCount = new AtomicInteger(0);
    private volatile long lastFrameTime = 0;

    private ChunkRenderManager() {}

    public static ChunkRenderManager getInstance() {
        return INSTANCE;
    }

    /**
     * Initialize the render manager. Must be called on the render thread.
     */
    public void initialize() {
        if (terrainArena != null) {
            terrainArena.dispose();
        }
        // 64MB initial terrain buffer (grows as needed)
        terrainArena = new GlBufferArena(64 * 1024 * 1024);
        LOGGER.info("ChunkRenderManager initialized with 64MB terrain buffer arena");
    }

    /**
     * Get or create a render section at the given section coordinates.
     */
    public RenderSection getOrCreateSection(int sectionX, int sectionY, int sectionZ) {
        long key = packSectionKey(sectionX, sectionY, sectionZ);
        return sections.computeIfAbsent(key, k -> {
            RenderSection section = new RenderSection(sectionX, sectionY, sectionZ);

            // Assign to a region
            int regionX = Math.floorDiv(sectionX, RenderRegion.SIZE_X);
            int regionY = Math.floorDiv(sectionY, RenderRegion.SIZE_Y);
            int regionZ = Math.floorDiv(sectionZ, RenderRegion.SIZE_Z);
            RenderRegion region = getOrCreateRegion(regionX, regionY, regionZ);

            int localX = Math.floorMod(sectionX, RenderRegion.SIZE_X);
            int localY = Math.floorMod(sectionY, RenderRegion.SIZE_Y);
            int localZ = Math.floorMod(sectionZ, RenderRegion.SIZE_Z);
            region.setSection(localX, localY, localZ, section);

            return section;
        });
    }

    /**
     * Remove a render section.
     */
    public void removeSection(int sectionX, int sectionY, int sectionZ) {
        long key = packSectionKey(sectionX, sectionY, sectionZ);
        RenderSection section = sections.remove(key);
        if (section != null) {
            section.releaseBuffer();
            RenderRegion region = section.getRegion();
            if (region != null) {
                int localX = Math.floorMod(sectionX, RenderRegion.SIZE_X);
                int localY = Math.floorMod(sectionY, RenderRegion.SIZE_Y);
                int localZ = Math.floorMod(sectionZ, RenderRegion.SIZE_Z);
                region.setSection(localX, localY, localZ, null);

                // Clean up empty regions
                if (region.isEmpty()) {
                    long regionKey = packRegionKey(region.getRegionX(), region.getRegionY(), region.getRegionZ());
                    regions.remove(regionKey);
                    region.dispose();
                }
            }
        }
    }

    /**
     * Mark a section as dirty (needs rebuild).
     */
    public void markSectionDirty(int sectionX, int sectionY, int sectionZ) {
        long key = packSectionKey(sectionX, sectionY, sectionZ);
        RenderSection section = sections.get(key);
        if (section != null) {
            section.markDirty();
            dirtyCount.incrementAndGet();
        }
    }

    /**
     * Get or create a render region.
     */
    private RenderRegion getOrCreateRegion(int regionX, int regionY, int regionZ) {
        long key = packRegionKey(regionX, regionY, regionZ);
        return regions.computeIfAbsent(key, k -> new RenderRegion(regionX, regionY, regionZ));
    }

    /**
     * Update per-frame statistics.
     */
    public void updateFrameStats(int visible, int regionCount, int draws, int saved, long vertices) {
        visibleSections.set(visible);
        visibleRegions.set(regionCount);
        drawCalls.set(draws);
        drawCallsSaved.set(saved);
        verticesRendered.set(vertices);
        lastFrameTime = System.nanoTime();
    }

    /**
     * Clear all sections and regions. Called on world unload or render reset.
     */
    public void clear() {
        for (RenderRegion region : regions.values()) {
            region.dispose();
        }
        regions.clear();
        sections.clear();
        dirtyCount.set(0);
        LOGGER.debug("ChunkRenderManager cleared: all sections and regions removed");
    }

    /**
     * Dispose all resources.
     */
    public void dispose() {
        clear();
        if (terrainArena != null) {
            terrainArena.dispose();
            terrainArena = null;
        }
    }

    // Key packing for ConcurrentHashMap lookups
    private static long packSectionKey(int x, int y, int z) {
        return ((long) (x & 0x3FFFFF)) | ((long) (z & 0x3FFFFF) << 22) | ((long) (y & 0xFFFFF) << 44);
    }

    private static long packRegionKey(int x, int y, int z) {
        return ((long) (x & 0xFFFFF)) | ((long) (z & 0xFFFFF) << 20) | ((long) (y & 0xFFFFF) << 40);
    }

    // Statistics getters
    public int getVisibleSections() { return visibleSections.get(); }
    public int getVisibleRegions() { return visibleRegions.get(); }
    public int getDrawCalls() { return drawCalls.get(); }
    public int getDrawCallsSaved() { return drawCallsSaved.get(); }
    public long getVerticesRendered() { return verticesRendered.get(); }
    public int getDirtyCount() { return dirtyCount.get(); }
    public int getTotalSections() { return sections.size(); }
    public int getTotalRegions() { return regions.size(); }
    public Collection<RenderRegion> getRegions() { return regions.values(); }
    public GlBufferArena getTerrainArena() { return terrainArena; }
}
