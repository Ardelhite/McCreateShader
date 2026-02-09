package com.imperialarchitects.mccreateshader.lod;

import com.imperialarchitects.mccreateshader.config.LodConfig;
import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.material.MapColor;
import org.slf4j.Logger;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Generates simplified LOD mesh data from full chunk data.
 *
 * LOD levels determine the resolution of the generated mesh:
 *   FULL:    1:1 block resolution (16x16 columns per chunk)
 *   HALF:    2:1 reduction (8x8 columns, averaging 2x2 blocks)
 *   QUARTER: 4:1 reduction (4x4 columns, averaging 4x4 blocks)
 *   MINIMAL: 8:1 reduction (2x2 columns, averaging 8x8 blocks)
 *
 * Each column in the LOD mesh is represented as a vertical quad
 * with the average color of the top blocks in that area.
 */
public final class LodMeshGenerator {

    private static final Logger LOGGER = LogUtils.getLogger();

    private LodMeshGenerator() {}

    /**
     * Get the resolution for a given detail level.
     */
    public static int getResolution(LodConfig.LodDetail detail) {
        return switch (detail) {
            case FULL -> 16;
            case HALF -> 8;
            case QUARTER -> 4;
            case MINIMAL -> 2;
        };
    }

    /**
     * Extract LOD data from a loaded chunk.
     *
     * @param chunk the loaded chunk
     * @param level the world
     * @param detail LOD detail level
     * @return LOD chunk data
     */
    public static LodChunkData extractFromChunk(LevelChunk chunk, Level level, LodConfig.LodDetail detail) {
        int resolution = getResolution(detail);
        int blocksPerCol = 16 / resolution;
        int chunkX = chunk.getPos().x;
        int chunkZ = chunk.getPos().z;

        LodChunkData data = new LodChunkData(chunkX, chunkZ, resolution);
        BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();

        for (int lz = 0; lz < resolution; lz++) {
            for (int lx = 0; lx < resolution; lx++) {
                int worldX = chunkX * 16 + lx * blocksPerCol;
                int worldZ = chunkZ * 16 + lz * blocksPerCol;

                // Sample blocks within this column area
                int maxHeight = Integer.MIN_VALUE;
                int colorCount = 0;
                int totalR = 0, totalG = 0, totalB = 0;

                for (int dz = 0; dz < blocksPerCol; dz++) {
                    for (int dx = 0; dx < blocksPerCol; dx++) {
                        int bx = worldX + dx;
                        int bz = worldZ + dz;

                        // Find top solid block
                        int topY = findTopSolidBlock(chunk, bx & 15, bz & 15);
                        if (topY > maxHeight) maxHeight = topY;

                        // Get block color
                        if (topY > level.getMinBuildHeight()) {
                            mpos.set(bx, topY, bz);
                            BlockState state = chunk.getBlockState(mpos);
                            int color = getBlockMapColor(state);
                            totalR += (color >> 16) & 0xFF;
                            totalG += (color >> 8) & 0xFF;
                            totalB += color & 0xFF;
                            colorCount++;
                        }
                    }
                }

                short height = (short) Math.max(maxHeight, level.getMinBuildHeight());
                int avgColor = colorCount > 0
                        ? (0xFF << 24) | ((totalR / colorCount) << 16) | ((totalG / colorCount) << 8) | (totalB / colorCount)
                        : 0xFF808080; // Default gray

                data.setColumn(lx, lz, height, avgColor, (byte) 0);
            }
        }

        return data;
    }

    /**
     * Generate vertex data for rendering a LOD chunk.
     * Produces quads for the top face of each column.
     *
     * Vertex format: position(3 float) + color(4 ubyte) + normal(3 float) = 28 bytes per vertex
     *
     * @param data LOD chunk data
     * @param camY camera Y for basic height-based shading
     * @return ByteBuffer with vertex data, or null if empty
     */
    public static ByteBuffer generateMesh(LodChunkData data, float camY) {
        int res = data.getResolution();
        int blocksPerCol = data.getBlocksPerColumn();
        int maxQuads = res * res;

        // 4 vertices per quad, 28 bytes per vertex
        ByteBuffer buf = ByteBuffer.allocateDirect(maxQuads * 4 * 28).order(ByteOrder.nativeOrder());

        int quadCount = 0;
        for (int lz = 0; lz < res; lz++) {
            for (int lx = 0; lx < res; lx++) {
                short height = data.getHeight(lx, lz);
                int color = data.getColor(lx, lz);

                // Apply basic height-based shading
                float shade = computeShade(height, camY);
                color = applyShade(color, shade);

                float x0 = data.getWorldX(lx);
                float z0 = data.getWorldZ(lz);
                float x1 = x0 + blocksPerCol;
                float z1 = z0 + blocksPerCol;
                float y = height;

                // Top face quad (4 vertices, counter-clockwise)
                putVertex(buf, x0, y, z0, color, 0, 1, 0);
                putVertex(buf, x0, y, z1, color, 0, 1, 0);
                putVertex(buf, x1, y, z1, color, 0, 1, 0);
                putVertex(buf, x1, y, z0, color, 0, 1, 0);

                quadCount++;
            }
        }

        buf.flip();
        return quadCount > 0 ? buf : null;
    }

    /**
     * Generate side face quads for height transitions between adjacent columns.
     */
    public static ByteBuffer generateSideMesh(LodChunkData data, LodChunkData northNeighbor,
                                               LodChunkData southNeighbor,
                                               LodChunkData westNeighbor,
                                               LodChunkData eastNeighbor) {
        int res = data.getResolution();
        int blocksPerCol = data.getBlocksPerColumn();

        // Estimate max side faces
        ByteBuffer buf = ByteBuffer.allocateDirect(res * res * 4 * 4 * 28).order(ByteOrder.nativeOrder());

        for (int lz = 0; lz < res; lz++) {
            for (int lx = 0; lx < res; lx++) {
                short h = data.getHeight(lx, lz);
                int color = data.getColor(lx, lz);

                float x0 = data.getWorldX(lx);
                float z0 = data.getWorldZ(lz);
                float x1 = x0 + blocksPerCol;
                float z1 = z0 + blocksPerCol;

                // Check each neighbor for height difference
                short hNorth = getNeighborHeight(data, northNeighbor, lx, lz - 1, res);
                short hSouth = getNeighborHeight(data, southNeighbor, lx, lz + 1, res);
                short hWest = getNeighborHeight(data, westNeighbor, lx - 1, lz, res);
                short hEast = getNeighborHeight(data, eastNeighbor, lx + 1, lz, res);

                // North face (-Z)
                if (h > hNorth) {
                    int sideColor = applyShade(color, 0.7f);
                    putVertex(buf, x1, h, z0, sideColor, 0, 0, -1);
                    putVertex(buf, x0, h, z0, sideColor, 0, 0, -1);
                    putVertex(buf, x0, hNorth, z0, sideColor, 0, 0, -1);
                    putVertex(buf, x1, hNorth, z0, sideColor, 0, 0, -1);
                }

                // South face (+Z)
                if (h > hSouth) {
                    int sideColor = applyShade(color, 0.7f);
                    putVertex(buf, x0, h, z1, sideColor, 0, 0, 1);
                    putVertex(buf, x1, h, z1, sideColor, 0, 0, 1);
                    putVertex(buf, x1, hSouth, z1, sideColor, 0, 0, 1);
                    putVertex(buf, x0, hSouth, z1, sideColor, 0, 0, 1);
                }

                // West face (-X)
                if (h > hWest) {
                    int sideColor = applyShade(color, 0.6f);
                    putVertex(buf, x0, h, z0, sideColor, -1, 0, 0);
                    putVertex(buf, x0, h, z1, sideColor, -1, 0, 0);
                    putVertex(buf, x0, hWest, z1, sideColor, -1, 0, 0);
                    putVertex(buf, x0, hWest, z0, sideColor, -1, 0, 0);
                }

                // East face (+X)
                if (h > hEast) {
                    int sideColor = applyShade(color, 0.8f);
                    putVertex(buf, x1, h, z1, sideColor, 1, 0, 0);
                    putVertex(buf, x1, h, z0, sideColor, 1, 0, 0);
                    putVertex(buf, x1, hEast, z0, sideColor, 1, 0, 0);
                    putVertex(buf, x1, hEast, z1, sideColor, 1, 0, 0);
                }
            }
        }

        buf.flip();
        return buf.remaining() > 0 ? buf : null;
    }

    private static short getNeighborHeight(LodChunkData data, LodChunkData neighbor,
                                           int lx, int lz, int res) {
        if (lx >= 0 && lx < res && lz >= 0 && lz < res) {
            return data.getHeight(lx, lz);
        }
        if (neighbor == null) return Short.MIN_VALUE;

        int nx = ((lx % res) + res) % res;
        int nz = ((lz % res) + res) % res;
        return neighbor.getHeight(nx, nz);
    }

    private static void putVertex(ByteBuffer buf, float x, float y, float z,
                                  int color, float nx, float ny, float nz) {
        buf.putFloat(x);
        buf.putFloat(y);
        buf.putFloat(z);
        buf.putInt(color);
        buf.putFloat(nx);
        buf.putFloat(ny);
        buf.putFloat(nz);
    }

    private static int findTopSolidBlock(LevelChunk chunk, int localX, int localZ) {
        int maxY = chunk.getHighestSectionPosition() + 15;
        int minY = chunk.getMinBuildHeight();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

        for (int y = maxY; y >= minY; y--) {
            pos.set(localX, y, localZ);
            BlockState state = chunk.getBlockState(pos);
            if (!state.isAir() && state.isSolidRender(chunk, pos)) {
                return y;
            }
        }
        return minY;
    }

    private static int getBlockMapColor(BlockState state) {
        MapColor mapColor = state.getMapColor(null, BlockPos.ZERO);
        return mapColor != null ? mapColor.col | 0xFF000000 : 0xFF808080;
    }

    private static float computeShade(float blockY, float camY) {
        // Simple height-based ambient: higher blocks are slightly brighter
        float base = 0.7f;
        float heightFactor = Math.min(1.0f, Math.max(0.0f, (blockY + 64) / 384.0f));
        return base + heightFactor * 0.3f;
    }

    private static int applyShade(int color, float shade) {
        int a = (color >> 24) & 0xFF;
        int r = (int) (((color >> 16) & 0xFF) * shade);
        int g = (int) (((color >> 8) & 0xFF) * shade);
        int b = (int) ((color & 0xFF) * shade);
        return (a << 24) | (Math.min(255, r) << 16) | (Math.min(255, g) << 8) | Math.min(255, b);
    }
}
