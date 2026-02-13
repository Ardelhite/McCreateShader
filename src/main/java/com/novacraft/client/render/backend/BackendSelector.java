package com.novacraft.client.render.backend;

import com.mojang.logging.LogUtils;
import com.novacraft.core.util.PlatformDetector;
import org.slf4j.Logger;

/**
 * Selects the optimal {@link RenderBackend} based on detected GL capabilities
 * and platform. Must be called after GL context creation (on the render thread).
 */
public final class BackendSelector {

    private static final Logger LOGGER = LogUtils.getLogger();

    private static RenderBackend activeBackend;

    private BackendSelector() {}

    /**
     * Detect and initialize the best available render backend.
     * Must be called on the render thread after the GL context is ready.
     *
     * @return the selected and initialized backend
     */
    public static RenderBackend selectAndInit() {
        if (activeBackend != null) {
            return activeBackend;
        }

        GLCapabilities.detect();
        RenderBackend backend = select();
        backend.init();
        activeBackend = backend;

        LOGGER.info("Selected render backend: {}", backend.getName());
        return backend;
    }

    /**
     * Select the best backend without initializing it.
     */
    private static RenderBackend select() {
        // macOS: maximum GL 4.1, use GL41Backend
        if (PlatformDetector.isMacOS()) {
            if (GLCapabilities.isVersionAtLeast(4, 1)) {
                return new GL41Backend();
            }
            LOGGER.warn("macOS with GL < 4.1 detected, falling back to GL 3.3");
            return new GL33Backend();
        }

        // Desktop: prefer highest available
        if (GLCapabilities.isVersionAtLeast(4, 5) || GLCapabilities.hasDSA()) {
            return new GL45Backend();
        }
        if (GLCapabilities.isVersionAtLeast(4, 3) || GLCapabilities.hasComputeShaders()) {
            return new GL43Backend();
        }
        if (GLCapabilities.isVersionAtLeast(4, 1)) {
            return new GL41Backend();
        }

        // Minimum: GL 3.3
        return new GL33Backend();
    }

    /**
     * @return the currently active backend, or null if not yet selected
     */
    public static RenderBackend getActiveBackend() {
        return activeBackend;
    }

    /**
     * Shutdown and clear the active backend.
     */
    public static void shutdown() {
        if (activeBackend != null) {
            activeBackend.shutdown();
            activeBackend = null;
        }
    }
}
