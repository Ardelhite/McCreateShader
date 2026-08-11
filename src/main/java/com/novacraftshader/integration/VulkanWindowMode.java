package com.novacraftshader.integration;

import com.novacraftshader.DevMode;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The state shared between the window-swap mixins and the mod proper.
 *
 * <p>In Vulkan-window mode the game window is created with {@code GLFW_NO_API}:
 * it has no GL context and never will, and everything visible in it comes from
 * {@link WindowVulkanPresenter}. The game's own rendering is not stubbed out --
 * it runs unchanged against a <em>shadow context</em>: a hidden GLFW window
 * whose GL context is made current on the render thread in place of the
 * visible window's. Every GL call the game, NeoForge or Sodium makes lands in
 * that context and works exactly as before; only the default framebuffer it
 * eventually blits to belongs to a window nobody can see.
 *
 * <p>That split is what makes the migration incremental. The GL pipeline stays
 * alive as the ground truth -- the TestController's {@code capture} still reads
 * the real frame the game drew -- while passes move one at a time to the
 * Vulkan presenter that owns the visible window. Stubbing GL instead would
 * have meant faking hundreds of {@code GlStateManager} entry points before the
 * first pixel, with no reference image to compare against afterwards.
 *
 * <p>Static because the mixins that call in have no instance to hold: the
 * window hint is applied inside the {@code Window} constructor and the flip
 * happens inside a static {@code RenderSystem} method. Everything here runs on
 * the render thread.
 */
public final class VulkanWindowMode {

    private static final Logger LOGGER = LoggerFactory.getLogger(VulkanWindowMode.class);

    private static long shadowWindow;
    private static long visibleWindow;
    private static volatile boolean vsyncRequested;
    private static volatile WindowVulkanPresenter presenter;
    private static long flips;

    private VulkanWindowMode() {}

    /** Whether the mode was requested at launch. Mixins only apply when true. */
    public static boolean isRequested() {
        return DevMode.isVulkanWindowEnabled();
    }

    /** Whether the swap actually happened: the game window has no GL context. */
    public static boolean isActive() {
        return shadowWindow != 0;
    }

    public static long shadowWindow() {
        return shadowWindow;
    }

    public static long visibleWindow() {
        return visibleWindow;
    }

    public static boolean isVsyncRequested() {
        return vsyncRequested;
    }

    public static long flipCount() {
        return flips;
    }

    public static WindowVulkanPresenter presenter() {
        return presenter;
    }

    public static void setPresenter(WindowVulkanPresenter value) {
        presenter = value;
    }

    /**
     * Stand-in for the {@code glfwMakeContextCurrent} the Window constructor
     * would have made against the visible window, which has no context to make
     * current. Creates the hidden shadow window and makes <em>its</em> context
     * current instead, so the {@code GL.createCapabilities()} that follows in
     * the constructor -- and every GL call after it -- works unchanged.
     */
    public static void installShadowContext(long gameWindow) {
        visibleWindow = gameWindow;

        // The same context the vanilla hints ask for: 3.2 core,
        // forward-compatible -- macOS promotes it to 4.1, exactly as it does
        // for the normal game window.
        GLFW.glfwDefaultWindowHints();
        GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
        GLFW.glfwWindowHint(GLFW.GLFW_CLIENT_API, GLFW.GLFW_OPENGL_API);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 3);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 2);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE, GLFW.GLFW_OPENGL_CORE_PROFILE);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_FORWARD_COMPAT, GLFW.GLFW_TRUE);

        // The size is irrelevant: the game renders into its own framebuffer
        // objects sized from the visible window, and only the final blit
        // lands on this window's invisible default framebuffer.
        shadowWindow = GLFW.glfwCreateWindow(640, 480, "NovaCraftShader shadow GL", 0, 0);
        if (shadowWindow == 0) {
            throw new IllegalStateException(
                    "The shadow GL window could not be created; the game cannot "
                            + "run without a GL context. Remove -Pwindow_vulkan to recover.");
        }
        GLFW.glfwMakeContextCurrent(shadowWindow);
        // Never let the hidden window pace anything.
        GLFW.glfwSwapInterval(0);
        LOGGER.info("Vulkan window mode: game window {} has GLFW_NO_API; GL lives on "
                + "shadow window {}. The visible window belongs to the Vulkan presenter.",
                gameWindow, shadowWindow);
    }

    /**
     * The game asked for vsync. The shadow context stays at interval 0 --
     * a hidden window must never block the render thread -- and the request is
     * recorded for the presenter to honour on the visible window instead.
     */
    public static void setVsyncRequested(boolean vsync) {
        vsyncRequested = vsync;
        GLFW.glfwSwapInterval(0);
    }

    /**
     * Stand-in for {@code glfwSwapBuffers(gameWindow)} inside
     * {@code RenderSystem.flipFrame}. Pumps the shadow context so GL work
     * drains, then lets the presenter put this frame's Vulkan output on the
     * visible window. This is the once-per-frame heartbeat of the mode.
     */
    public static void flip(long gameWindow) {
        flips++;
        if (shadowWindow != 0) {
            GLFW.glfwSwapBuffers(shadowWindow);
        }
        WindowVulkanPresenter current = presenter;
        if (current != null) {
            current.frame();
        }
        // Frame boundary for the mirrors, presented or skipped alike:
        // immediate draws must not accumulate across skipped frames, and the
        // arena rotation is what keeps in-flight frames' data alive.
        if (TerrainMirror.isInstalled()) {
            TerrainMirror.endFrame();
        }
        if (ImmediateMirror.isInstalled()) {
            ImmediateMirror.endFrame();
        }
    }
}
