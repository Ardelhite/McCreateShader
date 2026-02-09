package com.imperialarchitects.mccreateshader.lod;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Stores simplified chunk data for LOD rendering.
 * Each chunk (16x16 columns) stores:
 * - Height map: top solid block Y for each column
 * - Color map: average RGBA color for each column
 * - Biome ID: biome index for each column (affects tinting)
 *
 * Data is stored at the resolution determined by the LOD detail level:
 *   FULL:    16x16 = 256 columns
 *   HALF:     8x8  =  64 columns (2x2 blocks averaged)
 *   QUARTER:  4x4  =  16 columns (4x4 blocks averaged)
 *   MINIMAL:  2x2  =   4 columns (8x8 blocks averaged)
 */
public final class LodChunkData {

    /** Chunk coordinates. */
    private final int chunkX;
    private final int chunkZ;

    /** Resolution of this LOD data (columns per axis: 16, 8, 4, or 2). */
    private final int resolution;

    /** Height map (short per column). */
    private final short[] heightMap;

    /** Average color per column (packed ARGB int). */
    private final int[] colorMap;

    /** Biome index per column. */
    private final byte[] biomeMap;

    /** Timestamp of last update (epoch millis). */
    private long lastUpdated;

    /** Whether this data has been modified and needs saving. */
    private boolean dirty;

    public LodChunkData(int chunkX, int chunkZ, int resolution) {
        this.chunkX = chunkX;
        this.chunkZ = chunkZ;
        this.resolution = resolution;

        int size = resolution * resolution;
        this.heightMap = new short[size];
        this.colorMap = new int[size];
        this.biomeMap = new byte[size];
        this.lastUpdated = System.currentTimeMillis();
    }

    /**
     * Set the data for a column at local coordinates.
     */
    public void setColumn(int localX, int localZ, short height, int color, byte biome) {
        int idx = localX + localZ * resolution;
        heightMap[idx] = height;
        colorMap[idx] = color;
        biomeMap[idx] = biome;
        dirty = true;
    }

    /**
     * Get height at local coordinates.
     */
    public short getHeight(int localX, int localZ) {
        return heightMap[localX + localZ * resolution];
    }

    /**
     * Get color at local coordinates.
     */
    public int getColor(int localX, int localZ) {
        return colorMap[localX + localZ * resolution];
    }

    /**
     * Get biome at local coordinates.
     */
    public byte getBiome(int localX, int localZ) {
        return biomeMap[localX + localZ * resolution];
    }

    /**
     * Get the block size each column represents.
     * FULL=1, HALF=2, QUARTER=4, MINIMAL=8
     */
    public int getBlocksPerColumn() {
        return 16 / resolution;
    }

    /**
     * Serialize this chunk data to a byte array for database storage.
     * Format: [resolution(1)] [heights(res*res*2)] [colors(res*res*4)] [biomes(res*res)]
     */
    public byte[] serialize() {
        int size = resolution * resolution;
        int totalBytes = 1 + size * 2 + size * 4 + size;
        ByteBuffer buf = ByteBuffer.allocate(totalBytes).order(ByteOrder.LITTLE_ENDIAN);

        buf.put((byte) resolution);

        for (short h : heightMap) buf.putShort(h);
        for (int c : colorMap) buf.putInt(c);
        buf.put(biomeMap);

        return buf.array();
    }

    /**
     * Deserialize chunk data from a byte array.
     */
    public static LodChunkData deserialize(int chunkX, int chunkZ, byte[] data) {
        ByteBuffer buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);

        int resolution = buf.get() & 0xFF;
        LodChunkData chunk = new LodChunkData(chunkX, chunkZ, resolution);

        int size = resolution * resolution;
        for (int i = 0; i < size; i++) chunk.heightMap[i] = buf.getShort();
        for (int i = 0; i < size; i++) chunk.colorMap[i] = buf.getInt();
        buf.get(chunk.biomeMap, 0, size);

        chunk.dirty = false;
        return chunk;
    }

    /**
     * Compute an average color from multiple ARGB colors.
     */
    public static int averageColors(int... colors) {
        if (colors.length == 0) return 0;
        int totalR = 0, totalG = 0, totalB = 0, totalA = 0;
        for (int c : colors) {
            totalA += (c >> 24) & 0xFF;
            totalR += (c >> 16) & 0xFF;
            totalG += (c >> 8) & 0xFF;
            totalB += c & 0xFF;
        }
        int n = colors.length;
        return ((totalA / n) << 24) | ((totalR / n) << 16) | ((totalG / n) << 8) | (totalB / n);
    }

    // Getters
    public int getChunkX() { return chunkX; }
    public int getChunkZ() { return chunkZ; }
    public int getResolution() { return resolution; }
    public long getLastUpdated() { return lastUpdated; }
    public void setLastUpdated(long time) { this.lastUpdated = time; }
    public boolean isDirty() { return dirty; }
    public void setDirty(boolean dirty) { this.dirty = dirty; }

    /**
     * Get world-space block X for a local column index.
     */
    public int getWorldX(int localX) {
        return chunkX * 16 + localX * getBlocksPerColumn();
    }

    /**
     * Get world-space block Z for a local column index.
     */
    public int getWorldZ(int localZ) {
        return chunkZ * 16 + localZ * getBlocksPerColumn();
    }
}
