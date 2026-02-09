package com.imperialarchitects.mccreateshader.config;

import net.minecraftforge.common.ForgeConfigSpec;

public class RenderingConfig {

    public final ForgeConfigSpec.BooleanValue enableChunkOptimization;
    public final ForgeConfigSpec.BooleanValue enableCompactVertexFormat;
    public final ForgeConfigSpec.BooleanValue enableBatchedEntityRendering;
    public final ForgeConfigSpec.IntValue maxChunkRebuildThreads;

    RenderingConfig(ForgeConfigSpec.Builder builder) {
        builder.comment("Rendering optimization settings")
                .push("rendering");

        enableChunkOptimization = builder
                .comment("Enable optimized chunk rendering (Sodium-like batching)")
                .define("enableChunkOptimization", true);

        enableCompactVertexFormat = builder
                .comment("Use compact 20-byte vertex format instead of vanilla 32-byte")
                .define("enableCompactVertexFormat", true);

        enableBatchedEntityRendering = builder
                .comment("Enable batched entity rendering to reduce draw calls")
                .define("enableBatchedEntityRendering", true);

        maxChunkRebuildThreads = builder
                .comment("Maximum threads for chunk rebuild (0 = auto)")
                .defineInRange("maxChunkRebuildThreads", 0, 0, 16);

        builder.pop();
    }
}
