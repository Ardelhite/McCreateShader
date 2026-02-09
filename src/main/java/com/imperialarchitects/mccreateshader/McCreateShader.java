package com.imperialarchitects.mccreateshader;

import com.imperialarchitects.mccreateshader.compat.ModCompatManager;
import com.imperialarchitects.mccreateshader.config.MccsConfig;
import com.imperialarchitects.mccreateshader.core.ModuleManager;
import com.imperialarchitects.mccreateshader.core.PlatformDetector;
import com.mojang.logging.LogUtils;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.common.Mod;
import org.slf4j.Logger;

@Mod(McCreateShader.MOD_ID)
public class McCreateShader {
    public static final String MOD_ID = "mccreateshader";
    public static final String MOD_NAME = "McCreateShader";
    private static final Logger LOGGER = LogUtils.getLogger();

    public McCreateShader() {
        LOGGER.info("{} initializing...", MOD_NAME);

        // Detect platform (OS, CPU, Apple Silicon)
        PlatformDetector.detect();

        // Register configuration
        MccsConfig.register();

        // Register event handlers
        MinecraftForge.EVENT_BUS.register(this);

        // Initialize module manager
        ModuleManager.getInstance().initialize();

        // Scan for mod compatibility
        ModCompatManager.getInstance().scan();

        LOGGER.info("{} initialization complete ({})", MOD_NAME,
                ModCompatManager.getInstance().getStatusSummary());
    }
}
