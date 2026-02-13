package com.novacraft.client.render.backend;

import com.mojang.logging.LogUtils;
import com.novacraft.core.util.PlatformDetector;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;
import org.slf4j.Logger;

/**
 * Detects OpenGL version and available extensions at runtime.
 * Must be called on the render thread after GL context is available.
 */
public final class GLCapabilities {

    private static final Logger LOGGER = LogUtils.getLogger();

    private static boolean detected = false;
    private static int majorVersion;
    private static int minorVersion;
    private static String renderer = "";
    private static String vendor = "";
    private static String glVersion = "";

    // Extension availability
    private static boolean hasMultiDrawIndirect;
    private static boolean hasBaseVertex;
    private static boolean hasBufferStorage;
    private static boolean hasComputeShaders;
    private static boolean hasSSBO;
    private static boolean hasDSA; // Direct State Access
    private static boolean hasTextureStorage;

    private GLCapabilities() {}

    /**
     * Detect GL capabilities. Must be called on render thread.
     */
    public static void detect() {
        if (detected) return;
        detected = true;

        try {
            majorVersion = GL11.glGetInteger(GL30.GL_MAJOR_VERSION);
            minorVersion = GL11.glGetInteger(GL30.GL_MINOR_VERSION);
            renderer = GL11.glGetString(GL11.GL_RENDERER);
            vendor = GL11.glGetString(GL11.GL_VENDOR);
            glVersion = GL11.glGetString(GL11.GL_VERSION);

            // Check extensions and version-gated features
            hasBaseVertex = isVersionAtLeast(3, 2);
            hasTextureStorage = isVersionAtLeast(4, 2) || hasExtension("GL_ARB_texture_storage");
            hasComputeShaders = isVersionAtLeast(4, 3) || hasExtension("GL_ARB_compute_shader");
            hasSSBO = isVersionAtLeast(4, 3) || hasExtension("GL_ARB_shader_storage_buffer_object");
            hasMultiDrawIndirect = isVersionAtLeast(4, 3) || hasExtension("GL_ARB_multi_draw_indirect");
            hasBufferStorage = isVersionAtLeast(4, 4) || hasExtension("GL_ARB_buffer_storage");
            hasDSA = isVersionAtLeast(4, 5) || hasExtension("GL_ARB_direct_state_access");

            LOGGER.info("OpenGL: {} ({} / {})", glVersion, renderer, vendor);
            LOGGER.info("GL Version: {}.{}", majorVersion, minorVersion);
            LOGGER.info("GL Features: BaseVertex={}, ComputeShaders={}, SSBO={}, MDI={}, BufferStorage={}, DSA={}, TexStorage={}",
                    hasBaseVertex, hasComputeShaders, hasSSBO, hasMultiDrawIndirect, hasBufferStorage, hasDSA, hasTextureStorage);

            if (PlatformDetector.isMacOS() && !isVersionAtLeast(4, 1)) {
                LOGGER.warn("macOS OpenGL version < 4.1 detected. Some features may not work.");
            }
            if (PlatformDetector.isMacOS() && isVersionAtLeast(4, 2)) {
                LOGGER.info("Note: macOS maximum is OpenGL 4.1. Higher version reported may be from translation layer.");
            }
        } catch (Exception e) {
            LOGGER.error("Failed to detect GL capabilities", e);
        }
    }

    private static boolean hasExtension(String name) {
        try {
            int numExtensions = GL11.glGetInteger(GL30.GL_NUM_EXTENSIONS);
            for (int i = 0; i < numExtensions; i++) {
                if (name.equals(GL30.glGetStringi(GL11.GL_EXTENSIONS, i))) {
                    return true;
                }
            }
        } catch (Exception e) {
            LOGGER.debug("Error checking extension {}: {}", name, e.getMessage());
        }
        return false;
    }

    public static boolean isVersionAtLeast(int major, int minor) {
        return majorVersion > major || (majorVersion == major && minorVersion >= minor);
    }

    public static boolean isDetected() { return detected; }
    public static int getMajorVersion() { return majorVersion; }
    public static int getMinorVersion() { return minorVersion; }
    public static String getRenderer() { return renderer; }
    public static String getVendor() { return vendor; }
    public static String getGlVersion() { return glVersion; }

    public static boolean hasMultiDrawIndirect() { return hasMultiDrawIndirect; }
    public static boolean hasBaseVertex() { return hasBaseVertex; }
    public static boolean hasBufferStorage() { return hasBufferStorage; }
    public static boolean hasComputeShaders() { return hasComputeShaders; }
    public static boolean hasSSBO() { return hasSSBO; }
    public static boolean hasDSA() { return hasDSA; }
    public static boolean hasTextureStorage() { return hasTextureStorage; }

    /**
     * @return true if running on macOS with max GL 4.1 (no compute shaders, no SSBO)
     */
    public static boolean isMacOSConstrained() {
        return PlatformDetector.isMacOS() && !hasComputeShaders;
    }
}
