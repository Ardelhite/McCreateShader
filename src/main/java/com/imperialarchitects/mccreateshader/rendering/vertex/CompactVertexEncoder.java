package com.imperialarchitects.mccreateshader.rendering.vertex;

import java.nio.ByteBuffer;

/**
 * Encodes vertices into the compact 20-byte format.
 * Provides a streaming API for building compact vertex data from block rendering.
 *
 * Usage:
 *   encoder.begin(buffer);
 *   encoder.position(x, y, z).color(r, g, b, a).uv(u, v).lightmap(block, sky).normal(nx, ny, nz).endVertex();
 *   ...
 *   int vertexCount = encoder.end();
 */
public final class CompactVertexEncoder {

    private ByteBuffer buffer;
    private int vertexCount;
    private int startPosition;

    // Current vertex data
    private short posX, posY, posZ;
    private int color;
    private short texU, texV;
    private byte lightBlock, lightSky;
    private int packedNormal;

    /**
     * Begin encoding vertices into the given buffer.
     * The buffer must have sufficient remaining capacity.
     */
    public void begin(ByteBuffer buffer) {
        this.buffer = buffer;
        this.startPosition = buffer.position();
        this.vertexCount = 0;
    }

    /**
     * Set position for the current vertex.
     * Coordinates are relative to the section origin.
     *
     * @param x block-relative X
     * @param y block-relative Y
     * @param z block-relative Z
     */
    public CompactVertexEncoder position(float x, float y, float z) {
        this.posX = CompactVertexFormat.encodePosition(x);
        this.posY = CompactVertexFormat.encodePosition(y);
        this.posZ = CompactVertexFormat.encodePosition(z);
        return this;
    }

    /**
     * Set color for the current vertex.
     *
     * @param r red (0-255)
     * @param g green (0-255)
     * @param b blue (0-255)
     * @param a alpha (0-255)
     */
    public CompactVertexEncoder color(int r, int g, int b, int a) {
        this.color = CompactVertexFormat.packColor(r, g, b, a);
        return this;
    }

    /**
     * Set texture coordinates for the current vertex.
     *
     * @param u texture U (0.0 to 1.0)
     * @param v texture V (0.0 to 1.0)
     */
    public CompactVertexEncoder uv(float u, float v) {
        this.texU = CompactVertexFormat.encodeTexCoord(u);
        this.texV = CompactVertexFormat.encodeTexCoord(v);
        return this;
    }

    /**
     * Set lightmap values for the current vertex.
     *
     * @param blockLight block light level (0-15)
     * @param skyLight sky light level (0-15)
     */
    public CompactVertexEncoder lightmap(int blockLight, int skyLight) {
        this.lightBlock = (byte) (blockLight & 0xFF);
        this.lightSky = (byte) (skyLight & 0xFF);
        return this;
    }

    /**
     * Set normal for the current vertex.
     *
     * @param nx normal X (-1 to 1)
     * @param ny normal Y (-1 to 1)
     * @param nz normal Z (-1 to 1)
     */
    public CompactVertexEncoder normal(float nx, float ny, float nz) {
        this.packedNormal = CompactVertexFormat.packNormal(nx, ny, nz);
        return this;
    }

    /**
     * Finalize the current vertex and write it to the buffer.
     */
    public CompactVertexEncoder endVertex() {
        // Position (6 bytes)
        buffer.putShort(posX);
        buffer.putShort(posY);
        buffer.putShort(posZ);

        // Color (4 bytes)
        buffer.putInt(color);

        // TexCoord (4 bytes)
        buffer.putShort(texU);
        buffer.putShort(texV);

        // LightMap (2 bytes)
        buffer.put(lightBlock);
        buffer.put(lightSky);

        // Normal (4 bytes)
        buffer.putInt(packedNormal);

        vertexCount++;
        return this;
    }

    /**
     * Finish encoding and return vertex count.
     */
    public int end() {
        int count = vertexCount;
        buffer = null;
        return count;
    }

    /**
     * Get the number of bytes written since begin().
     */
    public int getBytesWritten() {
        if (buffer == null) return vertexCount * CompactVertexFormat.STRIDE;
        return buffer.position() - startPosition;
    }

    /**
     * Get the current vertex count.
     */
    public int getVertexCount() {
        return vertexCount;
    }

    /**
     * Convert vanilla lightmap packed int to block and sky light.
     * Vanilla packs as: (blockLight << 4) | (skyLight << 20)
     * but the vertex format uses shorts: blockLight in low short, skyLight in high short.
     *
     * @param packedLight vanilla packed lightmap value
     * @return block light in low byte, sky light in high byte
     */
    public static int unpackVanillaLight(int packedLight) {
        int block = (packedLight & 0xFFFF) >> 4;
        int sky = (packedLight >> 16) & 0xFFFF;
        sky = sky >> 4;
        return (sky << 8) | block;
    }
}
