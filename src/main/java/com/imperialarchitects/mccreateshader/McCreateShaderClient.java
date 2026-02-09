package com.imperialarchitects.mccreateshader;

import com.imperialarchitects.mccreateshader.compat.FlywheelCompat;
import com.imperialarchitects.mccreateshader.core.GLCapabilities;
import com.imperialarchitects.mccreateshader.core.PlatformDetector;
import com.imperialarchitects.mccreateshader.gui.MccsDebugOverlay;
import com.mojang.logging.LogUtils;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import org.slf4j.Logger;

/**
 * Client-side initialization. Handles GL capability detection and client-only setup.
 */
@Mod.EventBusSubscriber(modid = McCreateShader.MOD_ID, bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
public class McCreateShaderClient {

    private static final Logger LOGGER = LogUtils.getLogger();

    @SubscribeEvent
    public static void onClientSetup(FMLClientSetupEvent event) {
        LOGGER.info("McCreateShader client setup starting...");

        // Detect GL capabilities on the render thread
        event.enqueueWork(() -> {
            GLCapabilities.detect();

            if (GLCapabilities.isMacOSConstrained()) {
                LOGGER.info("Running on macOS with OpenGL 4.1 constraints — compute shaders disabled");
            }

            if (PlatformDetector.isAppleSilicon()) {
                LOGGER.info("Apple Silicon detected — enabling TBDR and unified memory optimizations");
            }
        });

        // Initialize compatibility layer
        FlywheelCompat.initialize();

        // Enable debug overlay by default in dev environment
        MccsDebugOverlay.setEnabled(false);

        LOGGER.info("McCreateShader client setup complete");
    }
}
