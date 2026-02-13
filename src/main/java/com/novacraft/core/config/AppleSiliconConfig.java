package com.novacraft.core.config;

public class AppleSiliconConfig {

    public final ConfigValue<Boolean> enableTbdrOptimization;
    public final ConfigValue<Boolean> enableUnifiedMemoryOptimization;
    public final ConfigValue<Boolean> enableFrontToBackSorting;

    public AppleSiliconConfig(ConfigValue<Boolean> enableTbdrOptimization,
                              ConfigValue<Boolean> enableUnifiedMemoryOptimization,
                              ConfigValue<Boolean> enableFrontToBackSorting) {
        this.enableTbdrOptimization = enableTbdrOptimization;
        this.enableUnifiedMemoryOptimization = enableUnifiedMemoryOptimization;
        this.enableFrontToBackSorting = enableFrontToBackSorting;
    }
}
