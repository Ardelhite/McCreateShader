package com.novacraft.forge;

import com.novacraft.forge.ForgeModCompat;
import com.novacraft.forge.ForgeConfigBridge;
import com.novacraft.core.ModuleManager;
import com.novacraft.core.util.PlatformDetector;
import com.mojang.logging.LogUtils;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.common.Mod;
import org.slf4j.Logger;

@Mod(NovaCraftMod.MOD_ID)
public class NovaCraftMod {
    public static final String MOD_ID = "novacraft";
    public static final String MOD_NAME = "NovaCraft Renderer";
    private static final Logger LOGGER = LogUtils.getLogger();

    public NovaCraftMod() {
        LOGGER.info("{} initializing...", MOD_NAME);

        // Detect platform (OS, CPU, Apple Silicon)
        PlatformDetector.detect();

        // Register configuration
        ForgeConfigBridge.register();

        // Register event handlers
        MinecraftForge.EVENT_BUS.register(this);

        // Initialize module manager
        ModuleManager.getInstance().initialize();

        // Scan for mod compatibility
        ForgeModCompat.getInstance().scan();

        LOGGER.info("{} initialization complete ({})", MOD_NAME,
                ForgeModCompat.getInstance().getStatusSummary());
    }
}
