package com.novacraft.client.render.backend;

import com.mojang.logging.LogUtils;
import org.lwjgl.opengl.*;
import org.slf4j.Logger;

import java.nio.ByteBuffer;

/**
 * Base class for all OpenGL backends. Provides common GL operations
 * and delegates state management to {@link GlStateManager41}.
 */
public abstract class AbstractGLBackend implements RenderBackend {

    protected static final Logger LOGGER = LogUtils.getLogger();

    @Override
    public void init() {
        GLCapabilities.detect();
        LOGGER.info("Render backend initialized: {}", getName());
    }

    @Override
    public void shutdown() {
        LOGGER.info("Render backend shutdown: {}", getName());
    }

    // ---- Buffer Operations (standard GL path) ----

    @Override
    public int createBuffer() {
        return GL15.glGenBuffers();
    }

    @Override
    public void deleteBuffer(int buffer) {
        GL15.glDeleteBuffers(buffer);
    }

    @Override
    public void bufferData(int buffer, ByteBuffer data, long size, int usage) {
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, buffer);
        if (data != null) {
            GL15.glBufferData(GL15.GL_ARRAY_BUFFER, data, usage);
        } else {
            GL15.glBufferData(GL15.GL_ARRAY_BUFFER, size, usage);
        }
    }

    @Override
    public void bufferSubData(int buffer, long offset, ByteBuffer data) {
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, buffer);
        GL15.glBufferSubData(GL15.GL_ARRAY_BUFFER, offset, data);
    }

    // ---- Draw Commands ----

    @Override
    public void drawElements(int mode, int count, int type, long offset) {
        GL11.glDrawElements(mode, count, type, offset);
    }

    @Override
    public void multiDrawElementsBaseVertex(int mode, int[] counts, int type,
                                            long[] offsets, int[] baseVertices) {
        // Fallback: issue individual draw calls
        for (int i = 0; i < counts.length; i++) {
            if (counts[i] > 0) {
                GL32.glDrawElementsBaseVertex(mode, counts[i], type, offsets[i], baseVertices[i]);
            }
        }
    }

    @Override
    public boolean multiDrawElementsIndirect(int mode, int type, int indirectBuffer,
                                             int drawCount, int stride) {
        return false; // Not supported by default
    }

    @Override
    public boolean dispatchCompute(int groupsX, int groupsY, int groupsZ) {
        return false; // Not supported by default
    }

    // ---- State Management (delegated to GlStateManager41) ----

    @Override
    public void useProgram(int program) {
        GlStateManager41.useProgram(program);
    }

    @Override
    public void bindVertexArray(int vao) {
        GlStateManager41.bindVertexArray(vao);
    }

    @Override
    public void bindTexture(int unit, int target, int texture) {
        GlStateManager41.bindTexture(unit, target, texture);
    }

    @Override
    public void setBlendEnabled(boolean enabled) {
        GlStateManager41.setBlendEnabled(enabled);
    }

    @Override
    public void setBlendFunc(int srcRGB, int dstRGB, int srcAlpha, int dstAlpha) {
        GlStateManager41.setBlendFunc(srcRGB, dstRGB, srcAlpha, dstAlpha);
    }

    @Override
    public void setDepthTestEnabled(boolean enabled) {
        GlStateManager41.setDepthTestEnabled(enabled);
    }

    @Override
    public void setDepthMask(boolean enabled) {
        GlStateManager41.setDepthMask(enabled);
    }

    @Override
    public void setDepthFunc(int func) {
        GlStateManager41.setDepthFunc(func);
    }

    @Override
    public void setCullEnabled(boolean enabled) {
        GlStateManager41.setCullEnabled(enabled);
    }

    @Override
    public void invalidateState() {
        GlStateManager41.invalidateState();
    }

    // ---- Default Capabilities ----

    @Override
    public boolean supportsComputeShaders() { return false; }

    @Override
    public boolean supportsSSBO() { return false; }

    @Override
    public boolean supportsMultiDrawIndirect() { return false; }

    @Override
    public boolean supportsDSA() { return false; }

    @Override
    public boolean supportsBufferStorage() { return false; }
}
