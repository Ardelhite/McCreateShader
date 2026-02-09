package com.imperialarchitects.mccreateshader.optimization.fps;

import com.imperialarchitects.mccreateshader.config.MccsConfig;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;

/**
 * Reduces FPS when the game window is not focused or minimized.
 * Significantly reduces CPU/GPU usage when the player is alt-tabbed.
 *
 * - Unfocused: limits to configurable FPS (default 15)
 * - Minimized: limits to configurable FPS (default 1)
 */
public final class DynamicFpsManager {

    private static final Logger LOGGER = LogUtils.getLogger();

    private static long lastFrameTimeMs = 0;
    private static boolean wasFocused = true;
    private static boolean wasMinimized = false;
    private static final FrameTimeTracker frameTracker = new FrameTimeTracker();

    private DynamicFpsManager() {}

    /**
     * Called at the start of each frame from MinecraftMixin.
     * Sleeps if the window is unfocused/minimized to limit FPS.
     */
    public static void onFrameStart(Minecraft mc) {
        frameTracker.beginFrame();

        if (!MccsConfig.PERFORMANCE.enableDynamicFps.get()) {
            return;
        }

        long windowHandle = mc.getWindow().getWindow();
        boolean focused = GLFW.glfwGetWindowAttrib(windowHandle, GLFW.GLFW_FOCUSED) == GLFW.GLFW_TRUE;
        boolean minimized = GLFW.glfwGetWindowAttrib(windowHandle, GLFW.GLFW_ICONIFIED) == GLFW.GLFW_TRUE;

        // Log state transitions
        if (focused != wasFocused) {
            LOGGER.debug("Window focus changed: {}", focused ? "focused" : "unfocused");
            wasFocused = focused;
        }
        if (minimized != wasMinimized) {
            LOGGER.debug("Window minimized changed: {}", minimized ? "minimized" : "restored");
            wasMinimized = minimized;
        }

        // Determine target FPS
        int targetFps;
        if (minimized) {
            targetFps = MccsConfig.PERFORMANCE.minimizedFpsLimit.get();
        } else if (!focused) {
            targetFps = MccsConfig.PERFORMANCE.unfocusedFpsLimit.get();
        } else {
            // Window is focused, no limiting
            lastFrameTimeMs = System.currentTimeMillis();
            return;
        }

        // Apply frame limiting via sleep
        if (targetFps <= 0) {
            // 0 FPS = pause rendering, sleep 1 second between checks
            sleep(1000);
        } else {
            long targetFrameTimeMs = 1000L / targetFps;
            long now = System.currentTimeMillis();
            long elapsed = now - lastFrameTimeMs;
            if (elapsed < targetFrameTimeMs) {
                sleep(targetFrameTimeMs - elapsed);
            }
        }
        lastFrameTimeMs = System.currentTimeMillis();
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * @return the frame time tracker for performance monitoring
     */
    public static FrameTimeTracker getFrameTracker() {
        return frameTracker;
    }
}
