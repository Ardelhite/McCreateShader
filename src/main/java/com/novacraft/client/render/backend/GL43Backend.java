package com.novacraft.client.render.backend;

import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL43;

/**
 * OpenGL 4.3 backend. Adds:
 * - Compute shaders
 * - Shader Storage Buffer Objects (SSBO)
 * - Multi-Draw Indirect (MDI)
 *
 * Not available on macOS (max GL 4.1).
 */
public final class GL43Backend extends AbstractGLBackend {

    @Override
    public String getName() {
        return "OpenGL 4.3";
    }

    @Override
    public boolean multiDrawElementsIndirect(int mode, int type, int indirectBuffer,
                                             int drawCount, int stride) {
        GL15.glBindBuffer(GL43.GL_DRAW_INDIRECT_BUFFER, indirectBuffer);
        GL43.glMultiDrawElementsIndirect(mode, type, 0L, drawCount, stride);
        return true;
    }

    @Override
    public boolean dispatchCompute(int groupsX, int groupsY, int groupsZ) {
        GL43.glDispatchCompute(groupsX, groupsY, groupsZ);
        return true;
    }

    @Override
    public boolean supportsComputeShaders() { return true; }

    @Override
    public boolean supportsSSBO() { return true; }

    @Override
    public boolean supportsMultiDrawIndirect() { return true; }
}
