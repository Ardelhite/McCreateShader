package com.imperialarchitects.mccreateshader.rendering.chunk;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;

/**
 * Represents a single 16x16x16 chunk section's render data.
 * Tracks the section's geometry state and GPU buffer allocation.
 *
 * Each section maps to a Minecraft chunk section (sub-chunk at a specific Y level).
 * The render data is stored in a shared GPU buffer managed by the parent RenderRegion.
 */
public final class RenderSection {

    /** Section coordinates in section-space. */
    private final int sectionX, sectionY, sectionZ;

    /** Absolute block origin of this section. */
    private final int originX, originY, originZ;

    /** The region this section belongs to. */
    private RenderRegion region;

    /** GPU buffer allocation. */
    private int bufferOffset = -1;
    private int bufferSize = 0;

    /** Vertex counts per render layer (solid, cutout, translucent). */
    private int vertexCountSolid = 0;
    private int vertexCountCutout = 0;
    private int vertexCountTranslucent = 0;

    /** Index counts per render layer. */
    private int indexCountSolid = 0;
    private int indexCountCutout = 0;
    private int indexCountTranslucent = 0;

    /** State flags. */
    private boolean dirty = true;
    private boolean empty = true;
    private boolean built = false;
    private long lastBuildFrame = -1;

    public RenderSection(int sectionX, int sectionY, int sectionZ) {
        this.sectionX = sectionX;
        this.sectionY = sectionY;
        this.sectionZ = sectionZ;
        this.originX = SectionPos.sectionToBlockCoord(sectionX);
        this.originY = SectionPos.sectionToBlockCoord(sectionY);
        this.originZ = SectionPos.sectionToBlockCoord(sectionZ);
    }

    /**
     * Mark this section as needing a rebuild.
     */
    public void markDirty() {
        this.dirty = true;
    }

    /**
     * Mark this section as built with the given vertex/index counts.
     */
    public void markBuilt(int solidVerts, int solidIdx,
                          int cutoutVerts, int cutoutIdx,
                          int translucentVerts, int translucentIdx,
                          long frame) {
        this.vertexCountSolid = solidVerts;
        this.indexCountSolid = solidIdx;
        this.vertexCountCutout = cutoutVerts;
        this.indexCountCutout = cutoutIdx;
        this.vertexCountTranslucent = translucentVerts;
        this.indexCountTranslucent = translucentIdx;
        this.empty = (solidVerts + cutoutVerts + translucentVerts) == 0;
        this.dirty = false;
        this.built = true;
        this.lastBuildFrame = frame;
    }

    /**
     * Release GPU buffer allocation.
     */
    public void releaseBuffer() {
        this.bufferOffset = -1;
        this.bufferSize = 0;
        this.built = false;
    }

    /**
     * Set the GPU buffer allocation for this section.
     */
    public void setBufferAllocation(int offset, int size) {
        this.bufferOffset = offset;
        this.bufferSize = size;
    }

    /**
     * Get the squared distance from the section center to a point.
     */
    public double distanceToSq(double x, double y, double z) {
        double dx = (originX + 8.0) - x;
        double dy = (originY + 8.0) - y;
        double dz = (originZ + 8.0) - z;
        return dx * dx + dy * dy + dz * dz;
    }

    /**
     * Get the block position at the section origin.
     */
    public BlockPos getOrigin() {
        return new BlockPos(originX, originY, originZ);
    }

    /**
     * Get total vertex count across all layers.
     */
    public int getTotalVertexCount() {
        return vertexCountSolid + vertexCountCutout + vertexCountTranslucent;
    }

    /**
     * Get total index count across all layers.
     */
    public int getTotalIndexCount() {
        return indexCountSolid + indexCountCutout + indexCountTranslucent;
    }

    // Getters
    public int getSectionX() { return sectionX; }
    public int getSectionY() { return sectionY; }
    public int getSectionZ() { return sectionZ; }
    public int getOriginX() { return originX; }
    public int getOriginY() { return originY; }
    public int getOriginZ() { return originZ; }
    public RenderRegion getRegion() { return region; }
    public void setRegion(RenderRegion region) { this.region = region; }
    public int getBufferOffset() { return bufferOffset; }
    public int getBufferSize() { return bufferSize; }
    public boolean isDirty() { return dirty; }
    public boolean isEmpty() { return empty; }
    public boolean isBuilt() { return built; }
    public long getLastBuildFrame() { return lastBuildFrame; }
    public int getVertexCountSolid() { return vertexCountSolid; }
    public int getIndexCountSolid() { return indexCountSolid; }
    public int getVertexCountCutout() { return vertexCountCutout; }
    public int getIndexCountCutout() { return indexCountCutout; }
    public int getVertexCountTranslucent() { return vertexCountTranslucent; }
    public int getIndexCountTranslucent() { return indexCountTranslucent; }
}
