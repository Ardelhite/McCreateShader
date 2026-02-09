package com.imperialarchitects.mccreateshader.config;

import net.minecraftforge.common.ForgeConfigSpec;

public class ShaderConfig {

    public final ForgeConfigSpec.BooleanValue enableShaders;
    public final ForgeConfigSpec.ConfigValue<String> shaderPackName;
    public final ForgeConfigSpec.BooleanValue enableShadowPass;
    public final ForgeConfigSpec.IntValue shadowMapResolution;
    public final ForgeConfigSpec.BooleanValue patchGL41Compatibility;

    ShaderConfig(ForgeConfigSpec.Builder builder) {
        builder.comment("Shader pipeline settings")
                .push("shader");

        enableShaders = builder
                .comment("Enable shader pack support (Iris-like)")
                .define("enableShaders", false);

        shaderPackName = builder
                .comment("Active shader pack name (empty = internal shaders)")
                .define("shaderPackName", "");

        enableShadowPass = builder
                .comment("Enable shadow rendering pass")
                .define("enableShadowPass", true);

        shadowMapResolution = builder
                .comment("Shadow map resolution")
                .defineInRange("shadowMapResolution", 1024, 256, 8192);

        patchGL41Compatibility = builder
                .comment("Automatically patch shader packs for OpenGL 4.1 compatibility (macOS)")
                .define("patchGL41Compatibility", true);

        builder.pop();
    }
}
