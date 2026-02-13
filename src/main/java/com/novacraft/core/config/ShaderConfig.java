package com.novacraft.core.config;

public class ShaderConfig {

    public final ConfigValue<Boolean> enableShaders;
    public final ConfigValue<String> shaderPackName;
    public final ConfigValue<Boolean> enableShadowPass;
    public final ConfigValue<Integer> shadowMapResolution;
    public final ConfigValue<Boolean> patchGL41Compatibility;

    public ShaderConfig(ConfigValue<Boolean> enableShaders,
                        ConfigValue<String> shaderPackName,
                        ConfigValue<Boolean> enableShadowPass,
                        ConfigValue<Integer> shadowMapResolution,
                        ConfigValue<Boolean> patchGL41Compatibility) {
        this.enableShaders = enableShaders;
        this.shaderPackName = shaderPackName;
        this.enableShadowPass = enableShadowPass;
        this.shadowMapResolution = shadowMapResolution;
        this.patchGL41Compatibility = patchGL41Compatibility;
    }
}
