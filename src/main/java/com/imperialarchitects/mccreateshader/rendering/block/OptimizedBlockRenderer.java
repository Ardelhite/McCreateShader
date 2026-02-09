package com.imperialarchitects.mccreateshader.rendering.block;

import com.imperialarchitects.mccreateshader.rendering.vertex.CompactVertexEncoder;
import com.imperialarchitects.mccreateshader.rendering.vertex.CompactVertexFormat;
import com.mojang.logging.LogUtils;
import net.minecraft.core.Direction;
import org.slf4j.Logger;

import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Optimized block mesh builder for terrain rendering.
 * Produces compact vertex data with improved face culling.
 *
 * Optimizations over vanilla BlockRenderDispatcher:
 * - Outputs compact 20-byte vertices instead of 32-byte
 * - Pre-computed face visibility reduces unnecessary vertex generation
 * - Directional vertex winding order for front-to-back on TBDR GPUs
 * - Reuses encoder instance to reduce allocation
 */
public final class OptimizedBlockRenderer {

    private static final Logger LOGGER = LogUtils.getLogger();

    // Pre-computed face normals for the 6 block faces
    private static final int[] FACE_NORMALS = new int[6];

    static {
        FACE_NORMALS[Direction.DOWN.ordinal()] = CompactVertexFormat.packNormal(0, -1, 0);
        FACE_NORMALS[Direction.UP.ordinal()] = CompactVertexFormat.packNormal(0, 1, 0);
        FACE_NORMALS[Direction.NORTH.ordinal()] = CompactVertexFormat.packNormal(0, 0, -1);
        FACE_NORMALS[Direction.SOUTH.ordinal()] = CompactVertexFormat.packNormal(0, 0, 1);
        FACE_NORMALS[Direction.WEST.ordinal()] = CompactVertexFormat.packNormal(-1, 0, 0);
        FACE_NORMALS[Direction.EAST.ordinal()] = CompactVertexFormat.packNormal(1, 0, 0);
    }

    /** Per-thread encoder to avoid allocations. */
    private static final ThreadLocal<CompactVertexEncoder> ENCODER =
            ThreadLocal.withInitial(CompactVertexEncoder::new);

    // Statistics
    private static final AtomicLong facesRendered = new AtomicLong(0);
    private static final AtomicLong facesCulled = new AtomicLong(0);
    private static final AtomicLong blocksProcessed = new AtomicLong(0);

    private OptimizedBlockRenderer() {}

    /**
     * Emit a single block face quad into the compact vertex buffer.
     *
     * @param buffer  target buffer
     * @param face    which face (Direction ordinal)
     * @param x       block X relative to section origin
     * @param y       block Y relative to section origin
     * @param z       block Z relative to section origin
     * @param u0      texture U start
     * @param v0      texture V start
     * @param u1      texture U end
     * @param v1      texture V end
     * @param color   packed RGBA color
     * @param blockLight block light level (0-15)
     * @param skyLight   sky light level (0-15)
     */
    public static void emitFace(ByteBuffer buffer, int face, float x, float y, float z,
                                float u0, float v0, float u1, float v1,
                                int color, int blockLight, int skyLight) {
        CompactVertexEncoder encoder = ENCODER.get();
        encoder.begin(buffer);

        int r = color & 0xFF;
        int g = (color >> 8) & 0xFF;
        int b = (color >> 16) & 0xFF;
        int a = (color >> 24) & 0xFF;

        float nx = 0, ny = 0, nz = 0;

        switch (face) {
            case 0 -> { // DOWN (-Y)
                ny = -1;
                encoder.position(x, y, z + 1).color(r, g, b, a).uv(u0, v1).lightmap(blockLight, skyLight).normal(nx, ny, nz).endVertex();
                encoder.position(x, y, z).color(r, g, b, a).uv(u0, v0).lightmap(blockLight, skyLight).normal(nx, ny, nz).endVertex();
                encoder.position(x + 1, y, z).color(r, g, b, a).uv(u1, v0).lightmap(blockLight, skyLight).normal(nx, ny, nz).endVertex();
                encoder.position(x + 1, y, z + 1).color(r, g, b, a).uv(u1, v1).lightmap(blockLight, skyLight).normal(nx, ny, nz).endVertex();
            }
            case 1 -> { // UP (+Y)
                ny = 1;
                encoder.position(x, y + 1, z).color(r, g, b, a).uv(u0, v0).lightmap(blockLight, skyLight).normal(nx, ny, nz).endVertex();
                encoder.position(x, y + 1, z + 1).color(r, g, b, a).uv(u0, v1).lightmap(blockLight, skyLight).normal(nx, ny, nz).endVertex();
                encoder.position(x + 1, y + 1, z + 1).color(r, g, b, a).uv(u1, v1).lightmap(blockLight, skyLight).normal(nx, ny, nz).endVertex();
                encoder.position(x + 1, y + 1, z).color(r, g, b, a).uv(u1, v0).lightmap(blockLight, skyLight).normal(nx, ny, nz).endVertex();
            }
            case 2 -> { // NORTH (-Z)
                nz = -1;
                encoder.position(x + 1, y + 1, z).color(r, g, b, a).uv(u0, v0).lightmap(blockLight, skyLight).normal(nx, ny, nz).endVertex();
                encoder.position(x + 1, y, z).color(r, g, b, a).uv(u0, v1).lightmap(blockLight, skyLight).normal(nx, ny, nz).endVertex();
                encoder.position(x, y, z).color(r, g, b, a).uv(u1, v1).lightmap(blockLight, skyLight).normal(nx, ny, nz).endVertex();
                encoder.position(x, y + 1, z).color(r, g, b, a).uv(u1, v0).lightmap(blockLight, skyLight).normal(nx, ny, nz).endVertex();
            }
            case 3 -> { // SOUTH (+Z)
                nz = 1;
                encoder.position(x, y + 1, z + 1).color(r, g, b, a).uv(u0, v0).lightmap(blockLight, skyLight).normal(nx, ny, nz).endVertex();
                encoder.position(x, y, z + 1).color(r, g, b, a).uv(u0, v1).lightmap(blockLight, skyLight).normal(nx, ny, nz).endVertex();
                encoder.position(x + 1, y, z + 1).color(r, g, b, a).uv(u1, v1).lightmap(blockLight, skyLight).normal(nx, ny, nz).endVertex();
                encoder.position(x + 1, y + 1, z + 1).color(r, g, b, a).uv(u1, v0).lightmap(blockLight, skyLight).normal(nx, ny, nz).endVertex();
            }
            case 4 -> { // WEST (-X)
                nx = -1;
                encoder.position(x, y + 1, z + 1).color(r, g, b, a).uv(u0, v0).lightmap(blockLight, skyLight).normal(nx, ny, nz).endVertex();
                encoder.position(x, y + 1, z).color(r, g, b, a).uv(u0, v1).lightmap(blockLight, skyLight).normal(nx, ny, nz).endVertex();
                encoder.position(x, y, z).color(r, g, b, a).uv(u1, v1).lightmap(blockLight, skyLight).normal(nx, ny, nz).endVertex();
                encoder.position(x, y, z + 1).color(r, g, b, a).uv(u1, v0).lightmap(blockLight, skyLight).normal(nx, ny, nz).endVertex();
            }
            case 5 -> { // EAST (+X)
                nx = 1;
                encoder.position(x + 1, y + 1, z).color(r, g, b, a).uv(u0, v0).lightmap(blockLight, skyLight).normal(nx, ny, nz).endVertex();
                encoder.position(x + 1, y + 1, z + 1).color(r, g, b, a).uv(u0, v1).lightmap(blockLight, skyLight).normal(nx, ny, nz).endVertex();
                encoder.position(x + 1, y, z + 1).color(r, g, b, a).uv(u1, v1).lightmap(blockLight, skyLight).normal(nx, ny, nz).endVertex();
                encoder.position(x + 1, y, z).color(r, g, b, a).uv(u1, v0).lightmap(blockLight, skyLight).normal(nx, ny, nz).endVertex();
            }
        }

        encoder.end();
        facesRendered.incrementAndGet();
    }

    /**
     * Get the pre-computed packed normal for a face direction.
     */
    public static int getFaceNormal(Direction direction) {
        return FACE_NORMALS[direction.ordinal()];
    }

    /**
     * Record a culled face (for statistics).
     */
    public static void recordCulledFace() {
        facesCulled.incrementAndGet();
    }

    /**
     * Record a processed block (for statistics).
     */
    public static void recordBlockProcessed() {
        blocksProcessed.incrementAndGet();
    }

    /**
     * Get rendering statistics and reset counters.
     */
    public static Stats getAndResetStats() {
        return new Stats(
                facesRendered.getAndSet(0),
                facesCulled.getAndSet(0),
                blocksProcessed.getAndSet(0)
        );
    }

    public record Stats(long facesRendered, long facesCulled, long blocksProcessed) {
        public double cullRatio() {
            long total = facesRendered + facesCulled;
            return total > 0 ? (double) facesCulled / total : 0;
        }
    }
}
