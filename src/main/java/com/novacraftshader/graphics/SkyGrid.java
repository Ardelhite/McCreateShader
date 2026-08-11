package com.novacraftshader.graphics;

import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * The sky as a screen-space grid whose vertex colours are computed on the CPU
 * from the camera's view rays.
 *
 * <p>The obvious way to draw a sky is a world-space dome, but transforming a
 * dome on the CPU runs into clipping: a triangle that crosses the w=0 plane
 * cannot be perspective-divided vertex by vertex, and the current pipeline
 * takes pre-projected positions. Fixing the geometry to the screen dissolves
 * the problem -- the grid always covers exactly the viewport, no vertex is
 * ever behind the camera, and the camera only moves the <em>colours</em>: each
 * vertex casts its ray through the inverse projection and the camera rotation,
 * and the ray's world-space elevation picks the colour. A dense enough grid
 * makes the interpolation indistinguishable from per-pixel evaluation for a
 * smooth gradient.
 *
 * <p>This is plan Phase 4 step 1: sky/clear driven by the real camera. Sun,
 * moon, stars and the sunrise glow belong to later increments; they need
 * textures and blending that the fixed colour pipeline does not carry yet.
 */
public final class SkyGrid {

    /** Grid density. 24x14 quads keeps vertex-colour banding invisible. */
    public static final int COLUMNS = 24;
    public static final int ROWS = 14;

    /** Two triangles per cell, six floats per vertex. */
    public static final int VERTEX_COUNT = COLUMNS * ROWS * 6;
    public static final int FLOAT_COUNT = VERTEX_COUNT * 6;

    /** All of the sky sits on the far plane, behind everything else. */
    private static final float DEPTH = 0.9999f;

    /** Elevation band over which the horizon blends into the sky. */
    private static final float HORIZON_LOW = -0.12f;
    private static final float HORIZON_HIGH = 0.10f;

    private SkyGrid() {}

    /**
     * Fill {@code out} (length {@link #FLOAT_COUNT}) with the grid.
     *
     * @param out            destination, interleaved position (x, y, z) and colour
     * @param cameraRotation the camera's world rotation; camera space looks down -Z
     * @param verticalFovDegrees the vertical field of view
     * @param aspect         viewport width over height
     * @param sky            zenith colour, r/g/b
     * @param horizon        colour at eye level, r/g/b
     * @param below          colour looking straight down, r/g/b
     */
    public static void build(float[] out, Quaternionf cameraRotation,
                             float verticalFovDegrees, float aspect,
                             float[] sky, float[] horizon, float[] below) {
        float tanV = (float) Math.tan(Math.toRadians(verticalFovDegrees) * 0.5);
        float tanH = tanV * aspect;

        Vector3f ray = new Vector3f();
        float[] color = new float[3];
        int cursor = 0;

        for (int row = 0; row < ROWS; row++) {
            float top = -1f + 2f * row / ROWS;
            float bottom = -1f + 2f * (row + 1) / ROWS;
            for (int column = 0; column < COLUMNS; column++) {
                float left = -1f + 2f * column / COLUMNS;
                float right = -1f + 2f * (column + 1) / COLUMNS;

                cursor = vertex(out, cursor, left, top, ray, cameraRotation,
                        tanH, tanV, sky, horizon, below, color);
                cursor = vertex(out, cursor, right, top, ray, cameraRotation,
                        tanH, tanV, sky, horizon, below, color);
                cursor = vertex(out, cursor, right, bottom, ray, cameraRotation,
                        tanH, tanV, sky, horizon, below, color);

                cursor = vertex(out, cursor, left, top, ray, cameraRotation,
                        tanH, tanV, sky, horizon, below, color);
                cursor = vertex(out, cursor, right, bottom, ray, cameraRotation,
                        tanH, tanV, sky, horizon, below, color);
                cursor = vertex(out, cursor, left, bottom, ray, cameraRotation,
                        tanH, tanV, sky, horizon, below, color);
            }
        }
    }

    private static int vertex(float[] out, int cursor, float ndcX, float ndcY,
                              Vector3f ray, Quaternionf rotation,
                              float tanH, float tanV,
                              float[] sky, float[] horizon, float[] below,
                              float[] color) {
        // Vulkan's NDC y points down; the camera's y points up. Camera space
        // looks down -Z (Camera.FORWARDS), so the ray through this pixel is:
        ray.set(ndcX * tanH, -ndcY * tanV, -1.0f).rotate(rotation).normalize();
        shade(ray.y, sky, horizon, below, color);

        out[cursor] = ndcX;
        out[cursor + 1] = ndcY;
        out[cursor + 2] = DEPTH;
        out[cursor + 3] = color[0];
        out[cursor + 4] = color[1];
        out[cursor + 5] = color[2];
        return cursor + 6;
    }

    /** Elevation to colour: below → horizon → sky, blended around eye level. */
    private static void shade(float elevation, float[] sky, float[] horizon,
                              float[] below, float[] out) {
        if (elevation >= HORIZON_HIGH) {
            // Ease from the horizon colour up to the zenith colour.
            float t = Math.min(1f, (elevation - HORIZON_HIGH) / (1f - HORIZON_HIGH) * 1.6f);
            lerp(horizon, sky, smooth(t), out);
        } else if (elevation >= HORIZON_LOW) {
            float t = (elevation - HORIZON_LOW) / (HORIZON_HIGH - HORIZON_LOW);
            lerp(below, horizon, smooth(t), out);
        } else {
            System.arraycopy(below, 0, out, 0, 3);
        }
    }

    private static float smooth(float t) {
        return t * t * (3f - 2f * t);
    }

    private static void lerp(float[] a, float[] b, float t, float[] out) {
        out[0] = a[0] + (b[0] - a[0]) * t;
        out[1] = a[1] + (b[1] - a[1]) * t;
        out[2] = a[2] + (b[2] - a[2]) * t;
    }
}
