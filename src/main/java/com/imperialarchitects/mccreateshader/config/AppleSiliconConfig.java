package com.imperialarchitects.mccreateshader.config;

import net.minecraftforge.common.ForgeConfigSpec;

public class AppleSiliconConfig {

    public final ForgeConfigSpec.BooleanValue enableTbdrOptimization;
    public final ForgeConfigSpec.BooleanValue enableUnifiedMemoryOptimization;
    public final ForgeConfigSpec.BooleanValue enableFrontToBackSorting;

    AppleSiliconConfig(ForgeConfigSpec.Builder builder) {
        builder.comment("Apple Silicon specific optimizations (only active on Apple Silicon Macs)")
                .push("apple_silicon");

        enableTbdrOptimization = builder
                .comment("Enable TBDR (Tile-Based Deferred Rendering) hints for Apple GPU")
                .define("enableTbdrOptimization", true);

        enableUnifiedMemoryOptimization = builder
                .comment("Optimize for unified memory architecture (reduce CPU-GPU copies)")
                .define("enableUnifiedMemoryOptimization", true);

        enableFrontToBackSorting = builder
                .comment("Sort opaque geometry front-to-back for better early-Z on tile-based GPU")
                .define("enableFrontToBackSorting", true);

        builder.pop();
    }
}
