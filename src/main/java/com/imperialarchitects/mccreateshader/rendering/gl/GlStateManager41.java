package com.imperialarchitects.mccreateshader.rendering.gl;

import org.lwjgl.opengl.*;

/**
 * OpenGL 4.1-compliant state manager that tracks and deduplicates GL state changes.
 * Avoids redundant driver calls by caching the current state.
 *
 * Specifically designed for macOS compatibility:
 * - Maximum OpenGL version: 4.1 Core Profile
 * - No compute shaders (4.3+)
 * - No SSBO (4.3+)
 * - No buffer storage (4.4+)
 * - No direct state access (4.5+)
 *
 * Available features on macOS OpenGL 4.1:
 * - glMultiDrawElementsBaseVertex (3.2 core)
 * - Uniform Buffer Objects
 * - Texture Buffer Objects
 * - Instanced rendering
 * - Transform feedback
 */
public final class GlStateManager41 {

    // Cached state
    private static int currentProgram = 0;
    private static int currentVao = 0;
    private static int currentVbo = 0;
    private static int currentEbo = 0;
    private static int currentTexture0 = 0;
    private static int currentTexture1 = 0;
    private static int activeTexUnit = GL13.GL_TEXTURE0;

    // Blend state
    private static boolean blendEnabled = false;
    private static int blendSrcRGB = GL11.GL_ONE;
    private static int blendDstRGB = GL11.GL_ZERO;
    private static int blendSrcAlpha = GL11.GL_ONE;
    private static int blendDstAlpha = GL11.GL_ZERO;

    // Depth state
    private static boolean depthTestEnabled = true;
    private static boolean depthMaskEnabled = true;
    private static int depthFunc = GL11.GL_LEQUAL;

    // Cull state
    private static boolean cullEnabled = true;
    private static int cullFace = GL11.GL_BACK;

    // Polygon offset
    private static boolean polygonOffsetEnabled = false;

    // State change counter for profiling
    private static long stateChanges = 0;
    private static long redundantChanges = 0;

    private GlStateManager41() {}

    /**
     * Bind a shader program.
     */
    public static void useProgram(int program) {
        if (currentProgram != program) {
            GL20.glUseProgram(program);
            currentProgram = program;
            stateChanges++;
        } else {
            redundantChanges++;
        }
    }

    /**
     * Bind a Vertex Array Object.
     */
    public static void bindVertexArray(int vao) {
        if (currentVao != vao) {
            GL30.glBindVertexArray(vao);
            currentVao = vao;
            stateChanges++;
        } else {
            redundantChanges++;
        }
    }

    /**
     * Bind a VBO to GL_ARRAY_BUFFER.
     */
    public static void bindArrayBuffer(int vbo) {
        if (currentVbo != vbo) {
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vbo);
            currentVbo = vbo;
            stateChanges++;
        } else {
            redundantChanges++;
        }
    }

    /**
     * Bind an EBO to GL_ELEMENT_ARRAY_BUFFER.
     */
    public static void bindElementBuffer(int ebo) {
        if (currentEbo != ebo) {
            GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, ebo);
            currentEbo = ebo;
            stateChanges++;
        } else {
            redundantChanges++;
        }
    }

    /**
     * Bind a texture to the specified texture unit.
     */
    public static void bindTexture(int unit, int target, int texture) {
        if (unit == GL13.GL_TEXTURE0 && target == GL11.GL_TEXTURE_2D && currentTexture0 == texture) {
            redundantChanges++;
            return;
        }
        if (unit == GL13.GL_TEXTURE1 && target == GL11.GL_TEXTURE_2D && currentTexture1 == texture) {
            redundantChanges++;
            return;
        }

        if (activeTexUnit != unit) {
            GL13.glActiveTexture(unit);
            activeTexUnit = unit;
        }
        GL11.glBindTexture(target, texture);
        if (unit == GL13.GL_TEXTURE0) currentTexture0 = texture;
        if (unit == GL13.GL_TEXTURE1) currentTexture1 = texture;
        stateChanges++;
    }

    /**
     * Enable or disable blending.
     */
    public static void setBlendEnabled(boolean enabled) {
        if (blendEnabled != enabled) {
            if (enabled) GL11.glEnable(GL11.GL_BLEND);
            else GL11.glDisable(GL11.GL_BLEND);
            blendEnabled = enabled;
            stateChanges++;
        } else {
            redundantChanges++;
        }
    }

    /**
     * Set blend function.
     */
    public static void setBlendFunc(int srcRGB, int dstRGB, int srcAlpha, int dstAlpha) {
        if (blendSrcRGB != srcRGB || blendDstRGB != dstRGB ||
                blendSrcAlpha != srcAlpha || blendDstAlpha != dstAlpha) {
            GL14.glBlendFuncSeparate(srcRGB, dstRGB, srcAlpha, dstAlpha);
            blendSrcRGB = srcRGB;
            blendDstRGB = dstRGB;
            blendSrcAlpha = srcAlpha;
            blendDstAlpha = dstAlpha;
            stateChanges++;
        } else {
            redundantChanges++;
        }
    }

    /**
     * Enable or disable depth testing.
     */
    public static void setDepthTestEnabled(boolean enabled) {
        if (depthTestEnabled != enabled) {
            if (enabled) GL11.glEnable(GL11.GL_DEPTH_TEST);
            else GL11.glDisable(GL11.GL_DEPTH_TEST);
            depthTestEnabled = enabled;
            stateChanges++;
        } else {
            redundantChanges++;
        }
    }

    /**
     * Set depth write mask.
     */
    public static void setDepthMask(boolean enabled) {
        if (depthMaskEnabled != enabled) {
            GL11.glDepthMask(enabled);
            depthMaskEnabled = enabled;
            stateChanges++;
        } else {
            redundantChanges++;
        }
    }

    /**
     * Set depth comparison function.
     */
    public static void setDepthFunc(int func) {
        if (depthFunc != func) {
            GL11.glDepthFunc(func);
            depthFunc = func;
            stateChanges++;
        } else {
            redundantChanges++;
        }
    }

    /**
     * Enable or disable face culling.
     */
    public static void setCullEnabled(boolean enabled) {
        if (cullEnabled != enabled) {
            if (enabled) GL11.glEnable(GL11.GL_CULL_FACE);
            else GL11.glDisable(GL11.GL_CULL_FACE);
            cullEnabled = enabled;
            stateChanges++;
        } else {
            redundantChanges++;
        }
    }

    /**
     * Set the cull face.
     */
    public static void setCullFace(int face) {
        if (cullFace != face) {
            GL11.glCullFace(face);
            cullFace = face;
            stateChanges++;
        } else {
            redundantChanges++;
        }
    }

    /**
     * Enable or disable polygon offset fill.
     */
    public static void setPolygonOffsetEnabled(boolean enabled) {
        if (polygonOffsetEnabled != enabled) {
            if (enabled) GL11.glEnable(GL11.GL_POLYGON_OFFSET_FILL);
            else GL11.glDisable(GL11.GL_POLYGON_OFFSET_FILL);
            polygonOffsetEnabled = enabled;
            stateChanges++;
        } else {
            redundantChanges++;
        }
    }

    /**
     * Set uniform int (sampler binding etc.).
     * No caching - uniform values are program-specific.
     */
    public static void setUniform1i(int location, int value) {
        GL20.glUniform1i(location, value);
        stateChanges++;
    }

    /**
     * Set uniform matrix 4x4.
     */
    public static void setUniformMatrix4f(int location, boolean transpose, float[] matrix) {
        GL20.glUniformMatrix4fv(location, transpose, matrix);
        stateChanges++;
    }

    /**
     * Reset cached state to unknown (call after external GL code may have changed state).
     */
    public static void invalidateState() {
        currentProgram = -1;
        currentVao = -1;
        currentVbo = -1;
        currentEbo = -1;
        currentTexture0 = -1;
        currentTexture1 = -1;
        activeTexUnit = -1;
        blendEnabled = false;
        depthTestEnabled = true;
        depthMaskEnabled = true;
        cullEnabled = true;
    }

    /**
     * Get and reset state change statistics.
     */
    public static long getAndResetStateChanges() {
        long changes = stateChanges;
        stateChanges = 0;
        return changes;
    }

    public static long getAndResetRedundantChanges() {
        long changes = redundantChanges;
        redundantChanges = 0;
        return changes;
    }
}
