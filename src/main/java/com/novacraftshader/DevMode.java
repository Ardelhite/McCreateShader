package com.novacraftshader;

/**
 * Gates for functionality that must not reach production artifacts: Vulkan
 * Validation Layers and the localhost TestController.
 *
 * <p>Both are driven by system properties set in the Gradle {@code client} run
 * configuration. A released jar is launched without them, so every gate here
 * reads false unless a developer deliberately opts in.
 */
public final class DevMode {

    private static final String DEV_PROPERTY = "novacraftshader.dev";
    private static final String VALIDATION_PROPERTY = "novacraftshader.vulkan.validation";
    private static final String TEST_CONTROLLER_PROPERTY = "novacraftshader.testcontroller";

    private DevMode() {}

    /** True in a Gradle dev run. Never true for a released artifact. */
    public static boolean isDevBuild() {
        return Boolean.getBoolean(DEV_PROPERTY);
    }

    /**
     * Whether Validation Layers were asked for. This is a request, not a
     * guarantee: the layer still has to be present on the machine, and the
     * capability layer decides whether it actually gets enabled.
     */
    public static boolean isValidationRequested() {
        return isDevBuild() && Boolean.getBoolean(VALIDATION_PROPERTY);
    }

    /**
     * Pretend this machine has no Vulkan.
     *
     * <p>Degrading cleanly when Vulkan is missing is a requirement, and it is
     * the one requirement that can normally only be tested on a machine that
     * happens to lack Vulkan. This makes that path reachable everywhere, so
     * every CI job checks it rather than only the one running on a bare
     * Windows runner.
     *
     * <p>Dev builds only, like everything else here.
     */
    public static boolean isVulkanForcedUnavailable() {
        return isDevBuild() && Boolean.getBoolean("novacraftshader.forceUnavailable");
    }

    /**
     * Take the render pass path even on a device that supports dynamic
     * rendering.
     *
     * <p>Both paths exist because the extension is not universal, and both need
     * exercising. Every machine available to test on supports dynamic
     * rendering, so without this the fallback would never run until it was
     * needed -- which is when a broken fallback is least welcome.
     */
    public static boolean isRenderPassForced() {
        return isDevBuild() && Boolean.getBoolean("novacraftshader.graphics.forceRenderPass");
    }

    /**
     * Whether the mixins that reach into Minecraft's render path may apply.
     *
     * <p>Off unless asked for, and read by a mixin config plugin rather than by
     * the mixins themselves. That difference is the point: when this is off,
     * the mixins are never applied and {@code LevelRenderer} is loaded with the
     * bytecode Minecraft shipped. A check inside an applied mixin would leave
     * the class transformed and the injection points in place, and would not
     * satisfy the plan's requirement (section 9.1) that installing this mod not
     * change how the game draws.
     *
     * <p>Read during class loading, long before the mod's own setup runs, so it
     * cannot depend on anything but a system property.
     */
    public static boolean isRenderInterceptionEnabled() {
        return isDevBuild() && Boolean.getBoolean("novacraftshader.render.intercept");
    }

    /**
     * Whether the game window should be created without an OpenGL context and
     * presented through Vulkan/Metal instead.
     *
     * <p>The window-swap mixins are gated on this the same way render
     * interception is gated: read by the mixin config plugin during class
     * loading, so when it is off, {@code Window} and {@code RenderSystem} are
     * loaded exactly as shipped. There is no run-time toggle for the same
     * reason there is none for interception -- by the time the game runs, the
     * classes are loaded one way or the other, and a window cannot change API
     * after creation anyway.
     *
     * <p>Dev builds only. This is the experimental renderer path of plan
     * Phase 4, entered via {@code -Pwindow_vulkan=true}.
     */
    public static boolean isVulkanWindowEnabled() {
        return isDevBuild() && Boolean.getBoolean("novacraftshader.window.vulkan");
    }

    /**
     * Which backend draws the swapped window: "vulkan" (default) or "metal".
     *
     * <p>The Metal value selects the native bridge's pass replay -- currently
     * the sky slice -- in place of the MoltenVK presenter. Same launch-time
     * nature as the window swap itself.
     */
    public static String windowBackend() {
        String raw = System.getProperty("novacraftshader.window.backend");
        return "metal".equalsIgnoreCase(raw) ? "metal" : "vulkan";
    }

    /**
     * Whether the TestController should start.
     *
     * <p>On in a dev run, since driving the game from CI is the point of having
     * one. Set {@code -Dnovacraftshader.testcontroller=off} to suppress it.
     * Never on outside a dev build, whatever the property says.
     */
    public static boolean isTestControllerEnabled() {
        return isDevBuild() && !"off".equalsIgnoreCase(testControllerSetting());
    }

    /**
     * Port to bind the TestController to. Zero means "pick a free one", which
     * is the default: the chosen port is published in the handshake file, so
     * parallel runs never collide on a fixed number.
     */
    public static int testControllerPort() {
        String raw = testControllerSetting();
        if (raw == null) {
            return 0;
        }
        try {
            int port = Integer.parseInt(raw.trim());
            return (port >= 0 && port <= 65535) ? port : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String testControllerSetting() {
        String raw = System.getProperty(TEST_CONTROLLER_PROPERTY);
        return (raw == null || raw.isBlank()) ? null : raw.trim();
    }
}
