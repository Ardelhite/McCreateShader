package com.imperialarchitects.mccreateshader.compat;

import com.imperialarchitects.mccreateshader.mixin.MixinPlugin;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

/**
 * Compatibility layer for Create mod's Flywheel rendering engine.
 *
 * When Flywheel is present:
 * - Our chunk rendering mixins are disabled (handled by MixinPlugin)
 * - We defer to Flywheel for entity/block entity batching
 * - Our culling still works (operates at a higher level)
 * - Memory optimization still works (operates on data structures)
 * - LOD system still works (renders beyond Flywheel's range)
 *
 * This class provides runtime checks and integration points
 * for when both mods coexist.
 */
public final class FlywheelCompat {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static boolean initialized = false;
    private static boolean flywheelActive = false;
    private static boolean createInstalled = false;

    private FlywheelCompat() {}

    /**
     * Initialize Flywheel compatibility. Called during client setup.
     */
    public static void initialize() {
        if (initialized) return;

        flywheelActive = MixinPlugin.isFlywheelPresent();

        if (flywheelActive) {
            // Check if Create mod is also present (Flywheel can exist standalone)
            createInstalled = isClassPresent("com.simibubi.create.Create");

            if (createInstalled) {
                LOGGER.info("Create mod detected with Flywheel rendering engine");
                LOGGER.info("  - Chunk rendering: Flywheel pipeline (our mixins disabled)");
                LOGGER.info("  - Block entities: Flywheel batched rendering");
                LOGGER.info("  - Culling/Memory/LOD: McCreateShader active");
            } else {
                LOGGER.info("Flywheel detected without Create mod");
            }
        }

        initialized = true;
    }

    /**
     * Whether Flywheel is present and active.
     */
    public static boolean isFlywheelActive() {
        return flywheelActive;
    }

    /**
     * Whether Create mod is installed (implies Flywheel).
     */
    public static boolean isCreateInstalled() {
        return createInstalled;
    }

    /**
     * Whether we should skip our custom block entity rendering
     * and let Flywheel handle it.
     */
    public static boolean shouldDeferBlockEntityRendering() {
        return flywheelActive;
    }

    /**
     * Whether we should skip our chunk rendering optimizations
     * (Flywheel has its own).
     */
    public static boolean shouldDeferChunkRendering() {
        return flywheelActive;
    }

    private static boolean isClassPresent(String className) {
        try {
            Class.forName(className, false, FlywheelCompat.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }
}
