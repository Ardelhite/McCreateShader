package com.imperialarchitects.mccreateshader.config;

import net.minecraftforge.common.ForgeConfigSpec;

public class CullingConfig {

    public final ForgeConfigSpec.BooleanValue enableFrustumCulling;
    public final ForgeConfigSpec.BooleanValue enableOcclusionCulling;
    public final ForgeConfigSpec.BooleanValue enableEntityCulling;
    public final ForgeConfigSpec.BooleanValue enableParticleCulling;
    public final ForgeConfigSpec.BooleanValue enableLeafCulling;
    public final ForgeConfigSpec.BooleanValue enableBlockEntityCulling;
    public final ForgeConfigSpec.DoubleValue entityCullingDistance;

    CullingConfig(ForgeConfigSpec.Builder builder) {
        builder.comment("Culling optimization settings")
                .push("culling");

        enableFrustumCulling = builder
                .comment("Enable frustum culling for chunks")
                .define("enableFrustumCulling", true);

        enableOcclusionCulling = builder
                .comment("Enable graph-based occlusion culling (Sodium-style)")
                .define("enableOcclusionCulling", true);

        enableEntityCulling = builder
                .comment("Enable entity frustum and distance culling")
                .define("enableEntityCulling", true);

        enableParticleCulling = builder
                .comment("Enable particle distance and frustum culling")
                .define("enableParticleCulling", true);

        enableLeafCulling = builder
                .comment("Enable leaf block internal face culling")
                .define("enableLeafCulling", true);

        enableBlockEntityCulling = builder
                .comment("Enable block entity culling")
                .define("enableBlockEntityCulling", true);

        entityCullingDistance = builder
                .comment("Maximum distance for entity rendering (blocks)")
                .defineInRange("entityCullingDistance", 64.0, 16.0, 256.0);

        builder.pop();
    }
}
