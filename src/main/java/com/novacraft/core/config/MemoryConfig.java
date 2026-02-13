package com.novacraft.core.config;

public class MemoryConfig {

    public final ConfigValue<Boolean> enableMemoryOptimization;
    public final ConfigValue<Boolean> enableBlockStateOptimization;
    public final ConfigValue<Boolean> enableModelDeduplication;
    public final ConfigValue<Boolean> enableQuadDeduplication;
    public final ConfigValue<Boolean> enableLazyNbt;

    public MemoryConfig(ConfigValue<Boolean> enableMemoryOptimization,
                        ConfigValue<Boolean> enableBlockStateOptimization,
                        ConfigValue<Boolean> enableModelDeduplication,
                        ConfigValue<Boolean> enableQuadDeduplication,
                        ConfigValue<Boolean> enableLazyNbt) {
        this.enableMemoryOptimization = enableMemoryOptimization;
        this.enableBlockStateOptimization = enableBlockStateOptimization;
        this.enableModelDeduplication = enableModelDeduplication;
        this.enableQuadDeduplication = enableQuadDeduplication;
        this.enableLazyNbt = enableLazyNbt;
    }
}
