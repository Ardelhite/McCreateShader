package com.novacraft.forge;

import com.novacraft.forge.ForgeModCompat;
import com.novacraft.forge.ForgeConfigBridge;
import com.novacraft.core.ModuleManager;
import com.novacraft.core.util.PlatformDetector;
import com.mojang.logging.LogUtils;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import org.slf4j.Logger;

@Mod(NovaCraftMod.MOD_ID)
public class NovaCraftMod {
    public static final String MOD_ID = "novacraft";
    public static final String MOD_NAME = "NovaCraft Renderer";
    private static final Logger LOGGER = LogUtils.getLogger();

    public NovaCraftMod(IEventBus modEventBus, ModContainer modContainer) {
        LOGGER.info("{} initializing...", MOD_NAME);

        // Detect platform (OS, CPU, Apple Silicon)
        PlatformDetector.detect();

        // Register configuration
        ForgeConfigBridge.register(modContainer);

        // Initialize module manager
        ModuleManager.getInstance().initialize();

        // Scan for mod compatibility
        ForgeModCompat.getInstance().scan();

        LOGGER.info("{} initialization complete ({})", MOD_NAME,
                ForgeModCompat.getInstance().getStatusSummary());
    }
}
