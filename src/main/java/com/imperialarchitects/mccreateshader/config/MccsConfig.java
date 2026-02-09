package com.imperialarchitects.mccreateshader.config;

import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.config.ModConfig;

/**
 * Master configuration class. Registers CLIENT and COMMON configs.
 */
public final class MccsConfig {

    public static final ForgeConfigSpec CLIENT_SPEC;
    public static final ForgeConfigSpec COMMON_SPEC;

    public static final RenderingConfig RENDERING;
    public static final ShaderConfig SHADER;
    public static final CullingConfig CULLING;
    public static final LodConfig LOD;
    public static final CtmConfig CTM;
    public static final MemoryConfig MEMORY;
    public static final PerformanceConfig PERFORMANCE;
    public static final ThreadingConfig THREADING;
    public static final AppleSiliconConfig APPLE_SILICON;

    static {
        // Client config (rendering, shaders, visual settings)
        ForgeConfigSpec.Builder clientBuilder = new ForgeConfigSpec.Builder();
        RENDERING = new RenderingConfig(clientBuilder);
        SHADER = new ShaderConfig(clientBuilder);
        CULLING = new CullingConfig(clientBuilder);
        LOD = new LodConfig(clientBuilder);
        CTM = new CtmConfig(clientBuilder);
        APPLE_SILICON = new AppleSiliconConfig(clientBuilder);
        CLIENT_SPEC = clientBuilder.build();

        // Common config (memory, performance, threading — applies to both sides)
        ForgeConfigSpec.Builder commonBuilder = new ForgeConfigSpec.Builder();
        MEMORY = new MemoryConfig(commonBuilder);
        PERFORMANCE = new PerformanceConfig(commonBuilder);
        THREADING = new ThreadingConfig(commonBuilder);
        COMMON_SPEC = commonBuilder.build();
    }

    private MccsConfig() {}

    public static void register() {
        ModLoadingContext.get().registerConfig(ModConfig.Type.CLIENT, CLIENT_SPEC, "mccreateshader-client.toml");
        ModLoadingContext.get().registerConfig(ModConfig.Type.COMMON, COMMON_SPEC, "mccreateshader-common.toml");
    }
}
