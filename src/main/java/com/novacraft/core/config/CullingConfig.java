package com.novacraft.core.config;

public class CullingConfig {

    public final ConfigValue<Boolean> enableFrustumCulling;
    public final ConfigValue<Boolean> enableOcclusionCulling;
    public final ConfigValue<Boolean> enableEntityCulling;
    public final ConfigValue<Boolean> enableParticleCulling;
    public final ConfigValue<Boolean> enableLeafCulling;
    public final ConfigValue<Boolean> enableBlockEntityCulling;
    public final ConfigValue<Double> entityCullingDistance;

    public CullingConfig(ConfigValue<Boolean> enableFrustumCulling,
                         ConfigValue<Boolean> enableOcclusionCulling,
                         ConfigValue<Boolean> enableEntityCulling,
                         ConfigValue<Boolean> enableParticleCulling,
                         ConfigValue<Boolean> enableLeafCulling,
                         ConfigValue<Boolean> enableBlockEntityCulling,
                         ConfigValue<Double> entityCullingDistance) {
        this.enableFrustumCulling = enableFrustumCulling;
        this.enableOcclusionCulling = enableOcclusionCulling;
        this.enableEntityCulling = enableEntityCulling;
        this.enableParticleCulling = enableParticleCulling;
        this.enableLeafCulling = enableLeafCulling;
        this.enableBlockEntityCulling = enableBlockEntityCulling;
        this.entityCullingDistance = entityCullingDistance;
    }
}
