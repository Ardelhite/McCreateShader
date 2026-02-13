package com.novacraft.client.render.backend;

import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL43;
import org.lwjgl.opengl.GL44;
import org.lwjgl.opengl.GL45;

import java.nio.ByteBuffer;

/**
 * OpenGL 4.5 backend. Adds:
 * - Direct State Access (DSA) - no need to bind before modifying
 * - Buffer Storage (immutable buffers, persistent mapping)
 * - All GL 4.3 features (compute, SSBO, MDI)
 *
 * Best performance on modern desktop GPUs (NVIDIA/AMD).
 */
public final class GL45Backend extends AbstractGLBackend {

    @Override
    public String getName() {
        return "OpenGL 4.5 DSA";
    }

    // ---- DSA Buffer Operations ----

    @Override
    public int createBuffer() {
        return GL45.glCreateBuffers();
    }

    @Override
    public void bufferData(int buffer, ByteBuffer data, long size, int usage) {
        // Use immutable buffer storage when possible
        int flags = GL44.GL_DYNAMIC_STORAGE_BIT;
        if (data != null) {
            GL45.glNamedBufferStorage(buffer, data, flags);
        } else {
            GL45.glNamedBufferStorage(buffer, size, flags);
        }
    }

    @Override
    public void bufferSubData(int buffer, long offset, ByteBuffer data) {
        GL45.glNamedBufferSubData(buffer, offset, data);
    }

    // ---- GL 4.3 Draw Commands ----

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

    // ---- Capabilities ----

    @Override
    public boolean supportsComputeShaders() { return true; }

    @Override
    public boolean supportsSSBO() { return true; }

    @Override
    public boolean supportsMultiDrawIndirect() { return true; }

    @Override
    public boolean supportsDSA() { return true; }

    @Override
    public boolean supportsBufferStorage() { return true; }
}
