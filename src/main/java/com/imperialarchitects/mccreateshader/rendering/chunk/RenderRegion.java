package com.imperialarchitects.mccreateshader.rendering.chunk;

import com.imperialarchitects.mccreateshader.rendering.gl.GlBufferArena;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.List;

/**
 * Groups multiple RenderSections into a region for batched draw calls.
 * Region size: 8x4x8 sections = 128x64x128 blocks.
 *
 * Benefits of region-based batching:
 * - Single VBO bind per region instead of per-section → reduces driver overhead
 * - glMultiDrawElementsBaseVertex batches all sections in one draw call
 * - Up to 256 sections per region → up to 256x fewer draw calls
 *
 * Each region owns a GPU buffer arena for its sections' vertex data.
 */
public final class RenderRegion {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** Region dimensions in sections. */
    public static final int SIZE_X = 8;
    public static final int SIZE_Y = 4;
    public static final int SIZE_Z = 8;
    public static final int TOTAL_SECTIONS = SIZE_X * SIZE_Y * SIZE_Z; // 256

    /** Region coordinates (in region-space, not section-space). */
    private final int regionX, regionY, regionZ;

    /** Sections in this region. Indexed as [x + z*SIZE_X + y*SIZE_X*SIZE_Z]. */
    private final RenderSection[] sections = new RenderSection[TOTAL_SECTIONS];
    private int activeSectionCount = 0;

    /** GPU buffer for this region's vertex data. */
    private GlBufferArena.Allocation bufferAllocation;

    /** Whether any section in this region needs a rebuild. */
    private boolean dirty = false;

    /** Whether this region has been disposed. */
    private boolean disposed = false;

    public RenderRegion(int regionX, int regionY, int regionZ) {
        this.regionX = regionX;
        this.regionY = regionY;
        this.regionZ = regionZ;
    }

    /**
     * Convert section coordinates to local index within this region.
     */
    public static int sectionIndex(int localX, int localY, int localZ) {
        return localX + localZ * SIZE_X + localY * SIZE_X * SIZE_Z;
    }

    /**
     * Add a section to this region.
     */
    public void setSection(int localX, int localY, int localZ, RenderSection section) {
        int index = sectionIndex(localX, localY, localZ);
        if (sections[index] == null && section != null) {
            activeSectionCount++;
        } else if (sections[index] != null && section == null) {
            activeSectionCount--;
        }
        sections[index] = section;
        if (section != null) {
            section.setRegion(this);
        }
    }

    /**
     * Get a section by local coordinates.
     */
    public RenderSection getSection(int localX, int localY, int localZ) {
        return sections[sectionIndex(localX, localY, localZ)];
    }

    /**
     * Get all non-empty, built sections for rendering.
     */
    public List<RenderSection> getVisibleSections() {
        List<RenderSection> visible = new ArrayList<>();
        for (RenderSection section : sections) {
            if (section != null && section.isBuilt() && !section.isEmpty()) {
                visible.add(section);
            }
        }
        return visible;
    }

    /**
     * Check if any section needs rebuilding.
     */
    public boolean hasDirtySections() {
        for (RenderSection section : sections) {
            if (section != null && section.isDirty()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Get the number of draw calls needed if not batched (one per non-empty section).
     */
    public int getUnbatchedDrawCallCount() {
        int count = 0;
        for (RenderSection section : sections) {
            if (section != null && section.isBuilt() && !section.isEmpty()) {
                count++;
            }
        }
        return count;
    }

    /**
     * Get the origin block coordinates of this region.
     */
    public int getOriginBlockX() {
        return regionX * SIZE_X * 16;
    }

    public int getOriginBlockY() {
        return regionY * SIZE_Y * 16;
    }

    public int getOriginBlockZ() {
        return regionZ * SIZE_Z * 16;
    }

    /**
     * Get the squared distance from the region center to a point.
     */
    public double distanceToSq(double x, double y, double z) {
        double cx = getOriginBlockX() + (SIZE_X * 16) / 2.0;
        double cy = getOriginBlockY() + (SIZE_Y * 16) / 2.0;
        double cz = getOriginBlockZ() + (SIZE_Z * 16) / 2.0;
        double dx = cx - x;
        double dy = cy - y;
        double dz = cz - z;
        return dx * dx + dy * dy + dz * dz;
    }

    /**
     * Dispose GPU resources owned by this region.
     */
    public void dispose() {
        if (disposed) return;
        disposed = true;

        for (int i = 0; i < TOTAL_SECTIONS; i++) {
            if (sections[i] != null) {
                sections[i].releaseBuffer();
                sections[i] = null;
            }
        }
        activeSectionCount = 0;
        bufferAllocation = null;
    }

    // Getters
    public int getRegionX() { return regionX; }
    public int getRegionY() { return regionY; }
    public int getRegionZ() { return regionZ; }
    public int getActiveSectionCount() { return activeSectionCount; }
    public boolean isEmpty() { return activeSectionCount == 0; }
    public boolean isDisposed() { return disposed; }
    public GlBufferArena.Allocation getBufferAllocation() { return bufferAllocation; }
    public void setBufferAllocation(GlBufferArena.Allocation allocation) { this.bufferAllocation = allocation; }
}
