package com.novacraft.core.config;

public class RenderingConfig {

    public final ConfigValue<Boolean> enableChunkOptimization;
    public final ConfigValue<Boolean> enableCompactVertexFormat;
    public final ConfigValue<Boolean> enableBatchedEntityRendering;
    public final ConfigValue<Integer> maxChunkRebuildThreads;

    public RenderingConfig(ConfigValue<Boolean> enableChunkOptimization,
                           ConfigValue<Boolean> enableCompactVertexFormat,
                           ConfigValue<Boolean> enableBatchedEntityRendering,
                           ConfigValue<Integer> maxChunkRebuildThreads) {
        this.enableChunkOptimization = enableChunkOptimization;
        this.enableCompactVertexFormat = enableCompactVertexFormat;
        this.enableBatchedEntityRendering = enableBatchedEntityRendering;
        this.maxChunkRebuildThreads = maxChunkRebuildThreads;
    }
}
