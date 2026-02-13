package com.novacraft.core.config;

public class PerformanceConfig {

    public final ConfigValue<Boolean> enableDynamicModelLoading;
    public final ConfigValue<Integer> modelCacheSize;
    public final ConfigValue<Boolean> enableDynamicFps;
    public final ConfigValue<Integer> unfocusedFpsLimit;
    public final ConfigValue<Integer> minimizedFpsLimit;

    public PerformanceConfig(ConfigValue<Boolean> enableDynamicModelLoading,
                             ConfigValue<Integer> modelCacheSize,
                             ConfigValue<Boolean> enableDynamicFps,
                             ConfigValue<Integer> unfocusedFpsLimit,
                             ConfigValue<Integer> minimizedFpsLimit) {
        this.enableDynamicModelLoading = enableDynamicModelLoading;
        this.modelCacheSize = modelCacheSize;
        this.enableDynamicFps = enableDynamicFps;
        this.unfocusedFpsLimit = unfocusedFpsLimit;
        this.minimizedFpsLimit = minimizedFpsLimit;
    }
}
