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
