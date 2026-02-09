package com.imperialarchitects.mccreateshader.config;

import net.minecraftforge.common.ForgeConfigSpec;

public class ThreadingConfig {

    public final ForgeConfigSpec.IntValue renderThreadCount;
    public final ForgeConfigSpec.IntValue ioThreadCount;
    public final ForgeConfigSpec.BooleanValue enableAppleSiliconScheduling;
    public final ForgeConfigSpec.BooleanValue enableParallelChunkGeneration;

    ThreadingConfig(ForgeConfigSpec.Builder builder) {
        builder.comment("Threading and parallelism settings")
                .push("threading");

        renderThreadCount = builder
                .comment("Number of render/chunk build threads (0 = auto-detect based on CPU)")
                .defineInRange("renderThreadCount", 0, 0, 32);

        ioThreadCount = builder
                .comment("Number of I/O threads for chunk loading/saving (0 = auto-detect)")
                .defineInRange("ioThreadCount", 0, 0, 16);

        enableAppleSiliconScheduling = builder
                .comment("Enable P/E core aware scheduling on Apple Silicon")
                .define("enableAppleSiliconScheduling", true);

        enableParallelChunkGeneration = builder
                .comment("Enable parallel chunk generation")
                .define("enableParallelChunkGeneration", true);

        builder.pop();
    }
}
