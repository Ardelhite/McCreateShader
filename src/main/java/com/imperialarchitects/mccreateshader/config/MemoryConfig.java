package com.imperialarchitects.mccreateshader.config;

import net.minecraftforge.common.ForgeConfigSpec;

public class MemoryConfig {

    public final ForgeConfigSpec.BooleanValue enableMemoryOptimization;
    public final ForgeConfigSpec.BooleanValue enableBlockStateOptimization;
    public final ForgeConfigSpec.BooleanValue enableModelDeduplication;
    public final ForgeConfigSpec.BooleanValue enableQuadDeduplication;
    public final ForgeConfigSpec.BooleanValue enableLazyNbt;

    MemoryConfig(ForgeConfigSpec.Builder builder) {
        builder.comment("Memory optimization settings (FerriteCore-like)")
                .push("memory");

        enableMemoryOptimization = builder
                .comment("Master switch for memory optimizations")
                .define("enableMemoryOptimization", true);

        enableBlockStateOptimization = builder
                .comment("Optimize BlockState neighbor table storage (~600MB reduction)")
                .define("enableBlockStateOptimization", true);

        enableModelDeduplication = builder
                .comment("Deduplicate multipart baked model data")
                .define("enableModelDeduplication", true);

        enableQuadDeduplication = builder
                .comment("Share identical BakedQuad vertex data across models")
                .define("enableQuadDeduplication", true);

        enableLazyNbt = builder
                .comment("Lazily initialize NBT compound tags")
                .define("enableLazyNbt", true);

        builder.pop();
    }
}
