package com.novacraft.core.config;

public class ThreadingConfig {

    public final ConfigValue<Integer> renderThreadCount;
    public final ConfigValue<Integer> ioThreadCount;
    public final ConfigValue<Boolean> enableAppleSiliconScheduling;
    public final ConfigValue<Boolean> enableParallelChunkGeneration;

    public ThreadingConfig(ConfigValue<Integer> renderThreadCount,
                           ConfigValue<Integer> ioThreadCount,
                           ConfigValue<Boolean> enableAppleSiliconScheduling,
                           ConfigValue<Boolean> enableParallelChunkGeneration) {
        this.renderThreadCount = renderThreadCount;
        this.ioThreadCount = ioThreadCount;
        this.enableAppleSiliconScheduling = enableAppleSiliconScheduling;
        this.enableParallelChunkGeneration = enableParallelChunkGeneration;
    }
}
