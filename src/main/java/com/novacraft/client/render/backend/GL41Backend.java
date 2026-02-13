package com.novacraft.client.render.backend;

import org.lwjgl.opengl.GL32;

/**
 * OpenGL 4.1 backend, targeting macOS Core Profile.
 * Adds proper multi-draw with base vertex (GL 3.2 core, but used here
 * as the primary batching mechanism on macOS).
 *
 * macOS constraints: no compute, no SSBO, no buffer storage, no DSA.
 */
public final class GL41Backend extends AbstractGLBackend {

    @Override
    public String getName() {
        return "OpenGL 4.1 (macOS)";
    }

    @Override
    public void multiDrawElementsBaseVertex(int mode, int[] counts, int type,
                                            long[] offsets, int[] baseVertices) {
        // GL 3.2 core - efficient batched draws
        for (int i = 0; i < counts.length; i++) {
            if (counts[i] > 0) {
                GL32.glDrawElementsBaseVertex(mode, counts[i], type, offsets[i], baseVertices[i]);
            }
        }
    }
}
