package com.imperialarchitects.mccreateshader.config;

import net.minecraftforge.common.ForgeConfigSpec;

public class PerformanceConfig {

    public final ForgeConfigSpec.BooleanValue enableDynamicModelLoading;
    public final ForgeConfigSpec.IntValue modelCacheSize;
    public final ForgeConfigSpec.BooleanValue enableDynamicFps;
    public final ForgeConfigSpec.IntValue unfocusedFpsLimit;
    public final ForgeConfigSpec.IntValue minimizedFpsLimit;

    PerformanceConfig(ForgeConfigSpec.Builder builder) {
        builder.comment("Performance optimization settings (ModernFix/ImmediatelyFast-like)")
                .push("performance");

        enableDynamicModelLoading = builder
                .comment("Enable lazy/dynamic model loading to reduce startup time")
                .define("enableDynamicModelLoading", true);

        modelCacheSize = builder
                .comment("Maximum number of models to keep in LRU cache")
                .defineInRange("modelCacheSize", 1024, 128, 8192);

        enableDynamicFps = builder
                .comment("Reduce FPS when game window is not focused")
                .define("enableDynamicFps", true);

        unfocusedFpsLimit = builder
                .comment("FPS limit when window is not focused")
                .defineInRange("unfocusedFpsLimit", 15, 1, 60);

        minimizedFpsLimit = builder
                .comment("FPS limit when window is minimized")
                .defineInRange("minimizedFpsLimit", 1, 0, 15);

        builder.pop();
    }
}
