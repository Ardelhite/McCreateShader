package com.novacraft.client.render.backend;

/**
 * Minimum OpenGL 3.3 backend. Guaranteed to work on all supported hardware.
 * No compute shaders, no SSBO, no MDI, no DSA, no buffer storage.
 */
public final class GL33Backend extends AbstractGLBackend {

    @Override
    public String getName() {
        return "OpenGL 3.3";
    }
}
