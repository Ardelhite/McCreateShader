package com.novacraftshader.graphics;

import java.util.List;

/**
 * A fixed scene whose correct rendering can be stated as exact pixel values.
 *
 * <p>Three axis-aligned quads at three depths, flat-shaded in pure red, green
 * and blue on a known background. Everything about that is deliberate:
 *
 * <ul>
 *   <li><b>Flat colours</b> mean every vertex of a quad carries the same colour,
 *       so interpolation cannot change it and the expected value is exact on any
 *       implementation rather than "close enough".</li>
 *   <li><b>Pure channels</b> (0.0 and 1.0) survive the conversion to 8-bit
 *       exactly. The background is written as {@code n/255} for the same reason.</li>
 *   <li><b>Overlapping at different depths</b> makes the depth test observable.
 *       A renderer that ignores depth, or reverses the comparison, produces
 *       different colours at the sample points rather than a subtly wrong image.</li>
 *   <li><b>Sample points well inside each region</b>, never near an edge, because
 *       rasterisation at an edge legitimately differs between implementations.</li>
 * </ul>
 *
 * <p>No Vulkan here on purpose: this is the definition of the scene and what it
 * should look like, separate from the machinery that draws it.
 */
public final class TestScene {

    /** Rendered size. Small enough to be quick, large enough to sample safely. */
    public static final int WIDTH = 256;
    public static final int HEIGHT = 256;

    /** Background, chosen so each component maps to an exact byte. */
    public static final float[] CLEAR_COLOR = {32f / 255f, 32f / 255f, 64f / 255f, 1.0f};

    private TestScene() {}

    /** An expected colour at a point, and why it should be that colour. */
    public record Expectation(int x, int y, int red, int green, int blue, String reason) {
    }

    /**
     * Vertex data: position (x, y, z) then colour (r, g, b), triangle list.
     *
     * <p>Vulkan's clip space has y pointing down and z from 0 at the near plane
     * to 1 at the far one, so a smaller z is nearer and wins the depth test.
     */
    public static float[] vertices() {
        return concat(
                // Red, z = 0.5, the left half.
                quad(-0.9f, -0.9f, 0.1f, 0.9f, 0.5f, 1f, 0f, 0f),
                // Green, z = 0.3, a band across the middle. Nearest of the three.
                quad(-0.4f, -0.4f, 0.6f, 0.4f, 0.3f, 0f, 1f, 0f),
                // Blue, z = 0.7, the right half. Farthest, so red covers it where
                // they overlap even though it is drawn afterwards.
                quad(-0.1f, -0.9f, 0.9f, 0.9f, 0.7f, 0f, 0f, 1f));
    }

    public static int vertexCount() {
        return vertices().length / 6;
    }

    /**
     * What the rendered image must contain.
     *
     * <p>Each point is chosen to distinguish one specific failure, so a mismatch
     * says what broke rather than just that something did.
     */
    public static List<Expectation> expectations() {
        return List.of(
                new Expectation(pixelX(-0.95f), pixelY(-0.95f), 32, 32, 64,
                        "the background, where no quad reaches"),
                new Expectation(pixelX(-0.7f), pixelY(0.0f), 255, 0, 0,
                        "red alone, proving geometry is drawn at all"),
                new Expectation(pixelX(0.0f), pixelY(0.0f), 0, 255, 0,
                        "green over red and blue, proving the nearest wins"),
                new Expectation(pixelX(0.8f), pixelY(0.0f), 0, 0, 255,
                        "blue alone, on the far side"),
                new Expectation(pixelX(0.0f), pixelY(0.7f), 255, 0, 0,
                        "red over blue, proving draw order does not override depth"),
                new Expectation(pixelX(0.0f), pixelY(-0.7f), 255, 0, 0,
                        "the same above the green band, ruling out a flipped y axis"));
    }

    /** Convert a clip-space x to a pixel column. */
    public static int pixelX(float clipX) {
        return Math.round((clipX + 1f) * 0.5f * WIDTH);
    }

    /** Convert a clip-space y to a pixel row. Vulkan's y points down. */
    public static int pixelY(float clipY) {
        return Math.round((clipY + 1f) * 0.5f * HEIGHT);
    }

    /**
     * Two triangles covering a rectangle at one depth, all six vertices sharing
     * a colour.
     */
    private static float[] quad(float left, float top, float right, float bottom,
                                float z, float red, float green, float blue) {
        return new float[]{
                left, top, z, red, green, blue,
                right, top, z, red, green, blue,
                right, bottom, z, red, green, blue,

                left, top, z, red, green, blue,
                right, bottom, z, red, green, blue,
                left, bottom, z, red, green, blue,
        };
    }

    private static float[] concat(float[]... parts) {
        int total = 0;
        for (float[] part : parts) {
            total += part.length;
        }
        float[] combined = new float[total];
        int offset = 0;
        for (float[] part : parts) {
            System.arraycopy(part, 0, combined, offset, part.length);
            offset += part.length;
        }
        return combined;
    }
}
