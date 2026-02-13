package com.novacraft.forge;

import com.novacraft.forge.compat.FlywheelCompat;
import com.novacraft.client.render.backend.GLCapabilities;
import com.novacraft.core.util.PlatformDetector;
import com.novacraft.client.gui.DebugOverlay;
import com.mojang.logging.LogUtils;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import org.slf4j.Logger;

/**
 * Client-side initialization. Handles GL capability detection and client-only setup.
 */
@Mod.EventBusSubscriber(modid = NovaCraftMod.MOD_ID, bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
public class ForgeClientSetup {

    private static final Logger LOGGER = LogUtils.getLogger();

    @SubscribeEvent
    public static void onClientSetup(FMLClientSetupEvent event) {
        LOGGER.info("NovaCraftMod client setup starting...");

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
        DebugOverlay.setEnabled(false);

        LOGGER.info("NovaCraftMod client setup complete");
    }
}
