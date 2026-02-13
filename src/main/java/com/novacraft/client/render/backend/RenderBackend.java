package com.novacraft.client.render.backend;

import java.nio.ByteBuffer;

/**
 * Abstract rendering backend interface.
 * Implementations: GL33, GL41 (macOS), GL43 (compute/MDI), GL45 (DSA), Vulkan.
 */
public interface RenderBackend {

    // ---- Lifecycle ----

    /** Human-readable name (e.g. "OpenGL 4.5 DSA"). */
    String getName();

    /** Initialize the backend. Called on render thread after GL context is available. */
    void init();

    /** Shutdown and release all resources. */
    void shutdown();

    // ---- Buffer Operations ----

    /** Create a new GPU buffer and return its handle. */
    int createBuffer();

    /** Delete a GPU buffer. */
    void deleteBuffer(int buffer);

    /**
     * Allocate and upload data to a buffer.
     * @param buffer buffer handle
     * @param data data to upload (or null for allocation only)
     * @param size total size in bytes
     * @param usage GL usage hint (e.g. GL_DYNAMIC_DRAW)
     */
    void bufferData(int buffer, ByteBuffer data, long size, int usage);

    /**
     * Upload data to a sub-region of an existing buffer.
     * @param buffer buffer handle
     * @param offset byte offset into the buffer
     * @param data data to upload
     */
    void bufferSubData(int buffer, long offset, ByteBuffer data);

    // ---- Draw Commands ----

    /**
     * Standard indexed draw call.
     */
    void drawElements(int mode, int count, int type, long offset);

    /**
     * Multi-draw with base vertex (GL 3.2+). Batches multiple draw calls.
     */
    void multiDrawElementsBaseVertex(int mode, int[] counts, int type,
                                     long[] offsets, int[] baseVertices);

    /**
     * Multi-draw indirect (GL 4.3+). Returns false if not supported.
     * @param mode draw mode (GL_TRIANGLES etc.)
     * @param indirectBuffer handle to buffer containing DrawElementsIndirectCommand structs
     * @param drawCount number of draws
     * @param stride stride between commands (0 = tightly packed)
     */
    boolean multiDrawElementsIndirect(int mode, int type, int indirectBuffer,
                                      int drawCount, int stride);

    /**
     * Dispatch a compute shader (GL 4.3+). Returns false if not supported.
     */
    boolean dispatchCompute(int groupsX, int groupsY, int groupsZ);

    // ---- State Management (delegated to GlStateManager41 for GL backends) ----

    void useProgram(int program);
    void bindVertexArray(int vao);
    void bindTexture(int unit, int target, int texture);
    void setBlendEnabled(boolean enabled);
    void setBlendFunc(int srcRGB, int dstRGB, int srcAlpha, int dstAlpha);
    void setDepthTestEnabled(boolean enabled);
    void setDepthMask(boolean enabled);
    void setDepthFunc(int func);
    void setCullEnabled(boolean enabled);

    /** Mark all cached state as unknown (after external GL code runs). */
    void invalidateState();

    // ---- Capability Queries ----

    boolean supportsComputeShaders();
    boolean supportsSSBO();
    boolean supportsMultiDrawIndirect();
    boolean supportsDSA();
    boolean supportsBufferStorage();
}
