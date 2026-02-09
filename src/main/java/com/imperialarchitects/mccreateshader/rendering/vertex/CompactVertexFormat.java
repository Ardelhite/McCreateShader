package com.imperialarchitects.mccreateshader.rendering.vertex;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL33;

/**
 * Compact 20-byte vertex format for terrain rendering.
 * Reduces memory bandwidth by 37.5% compared to vanilla's 32-byte format.
 *
 * Layout (20 bytes total):
 *   Offset  0: Position XYZ  - 3 x short (6 bytes)
 *              Fixed-point 1/4096 precision, relative to section origin.
 *              Range: [-8, 24) blocks → covers 16-block section with 8-block margin.
 *   Offset  6: Color RGBA    - 4 x ubyte (4 bytes)
 *              Vertex color for biome tinting and AO.
 *   Offset 10: Texture UV    - 2 x ushort (4 bytes)
 *              Normalized atlas coordinates (0-65535 → 0.0-1.0).
 *   Offset 14: LightMap      - 2 x ubyte (2 bytes)
 *              Block light (0-15) and sky light (0-15).
 *   Offset 16: Normal        - packed int (4 bytes)
 *              10-10-10-2 SNorm format (GL_INT_2_10_10_10_REV).
 *
 * Vanilla BLOCK format comparison (32 bytes):
 *   Position: 3 x float (12), Color: 4 x ubyte (4),
 *   UV: 2 x float (8), LightMap: 2 x short (4), Normal: 3 byte + pad (4)
 */
public final class CompactVertexFormat {

    /** Stride in bytes for one vertex. */
    public static final int STRIDE = 20;

    /** Vanilla stride for comparison. */
    public static final int VANILLA_STRIDE = 32;

    // Attribute indices
    public static final int ATTRIB_POSITION = 0;
    public static final int ATTRIB_COLOR = 1;
    public static final int ATTRIB_TEXCOORD = 2;
    public static final int ATTRIB_LIGHTMAP = 3;
    public static final int ATTRIB_NORMAL = 4;

    // Byte offsets within vertex
    public static final int OFFSET_POSITION = 0;
    public static final int OFFSET_COLOR = 6;
    public static final int OFFSET_TEXCOORD = 10;
    public static final int OFFSET_LIGHTMAP = 14;
    public static final int OFFSET_NORMAL = 16;

    /** Scale factor for position encoding. Multiply block-relative coords by this. */
    public static final float POSITION_SCALE = 4096.0f;

    /** Inverse scale for decoding in shader. */
    public static final float POSITION_INV_SCALE = 1.0f / POSITION_SCALE;

    /** Scale factor for texture coordinate encoding. */
    public static final float TEXCOORD_SCALE = 65535.0f;

    private CompactVertexFormat() {}

    /**
     * Set up vertex attribute pointers for the compact format.
     * Assumes the appropriate VBO and VAO are already bound.
     */
    public static void setupVertexAttributes() {
        // Position: 3 x short, not normalized (decoded in shader)
        GL20.glVertexAttribPointer(ATTRIB_POSITION, 3, GL11.GL_SHORT, false, STRIDE, OFFSET_POSITION);
        GL20.glEnableVertexAttribArray(ATTRIB_POSITION);

        // Color: 4 x unsigned byte, normalized to [0,1]
        GL20.glVertexAttribPointer(ATTRIB_COLOR, 4, GL11.GL_UNSIGNED_BYTE, true, STRIDE, OFFSET_COLOR);
        GL20.glEnableVertexAttribArray(ATTRIB_COLOR);

        // Texture: 2 x unsigned short, normalized to [0,1]
        GL20.glVertexAttribPointer(ATTRIB_TEXCOORD, 2, GL11.GL_UNSIGNED_SHORT, true, STRIDE, OFFSET_TEXCOORD);
        GL20.glEnableVertexAttribArray(ATTRIB_TEXCOORD);

        // LightMap: 2 x unsigned byte (integer attribute, not normalized)
        GL30.glVertexAttribIPointer(ATTRIB_LIGHTMAP, 2, GL11.GL_UNSIGNED_BYTE, STRIDE, OFFSET_LIGHTMAP);
        GL20.glEnableVertexAttribArray(ATTRIB_LIGHTMAP);

        // Normal: packed 10-10-10-2 (GL_INT_2_10_10_10_REV), normalized
        GL20.glVertexAttribPointer(ATTRIB_NORMAL, 4, GL33.GL_INT_2_10_10_10_REV, true, STRIDE, OFFSET_NORMAL);
        GL20.glEnableVertexAttribArray(ATTRIB_NORMAL);
    }

    /**
     * Disable all vertex attribute arrays for the compact format.
     */
    public static void disableVertexAttributes() {
        GL20.glDisableVertexAttribArray(ATTRIB_POSITION);
        GL20.glDisableVertexAttribArray(ATTRIB_COLOR);
        GL20.glDisableVertexAttribArray(ATTRIB_TEXCOORD);
        GL20.glDisableVertexAttribArray(ATTRIB_LIGHTMAP);
        GL20.glDisableVertexAttribArray(ATTRIB_NORMAL);
    }

    /**
     * Encode a position component as a fixed-point short.
     * @param value block-relative coordinate
     * @return fixed-point short value
     */
    public static short encodePosition(float value) {
        return (short) Math.round(value * POSITION_SCALE);
    }

    /**
     * Encode a texture coordinate as an unsigned short.
     * @param uv texture coordinate (0.0 to 1.0)
     * @return unsigned short value (0 to 65535)
     */
    public static short encodeTexCoord(float uv) {
        return (short) (int) (uv * TEXCOORD_SCALE);
    }

    /**
     * Pack RGBA color bytes into a single int.
     */
    public static int packColor(int r, int g, int b, int a) {
        return (a & 0xFF) << 24 | (b & 0xFF) << 16 | (g & 0xFF) << 8 | (r & 0xFF);
    }

    /**
     * Pack a normal vector into 10-10-10-2 format (GL_INT_2_10_10_10_REV).
     */
    public static int packNormal(float nx, float ny, float nz) {
        int x = packSnorm10(nx);
        int y = packSnorm10(ny);
        int z = packSnorm10(nz);
        return (x & 0x3FF) | ((y & 0x3FF) << 10) | ((z & 0x3FF) << 20);
    }

    private static int packSnorm10(float value) {
        int scaled = Math.round(value * 511.0f);
        return Math.max(-512, Math.min(511, scaled));
    }

    /**
     * @return the memory savings ratio compared to vanilla format
     */
    public static float getMemorySavingsRatio() {
        return 1.0f - ((float) STRIDE / VANILLA_STRIDE);
    }
}
