package com.novacraft.forge;

import net.neoforged.neoforge.common.ModConfigSpec;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.config.ModConfig;

import com.novacraft.core.config.*;

/**
 * Master configuration class. Builds ModConfigSpec and wraps values
 * as platform-independent ConfigValue instances. Registers CLIENT and COMMON configs.
 */
public final class ForgeConfigBridge {

    public static final ModConfigSpec CLIENT_SPEC;
    public static final ModConfigSpec COMMON_SPEC;

    public static final RenderingConfig RENDERING;
    public static final ShaderConfig SHADER;
    public static final CullingConfig CULLING;
    public static final LodConfig LOD;
    public static final CtmConfig CTM;
    public static final MemoryConfig MEMORY;
    public static final PerformanceConfig PERFORMANCE;
    public static final ThreadingConfig THREADING;
    public static final AppleSiliconConfig APPLE_SILICON;

    /** Wraps a ModConfigSpec value as a platform-independent ConfigValue. */
    private static class ForgeConfigVal<T> implements ConfigValue<T> {
        private final ModConfigSpec.ConfigValue<T> wrapped;
        private final T defaultValue;

        ForgeConfigVal(ModConfigSpec.ConfigValue<T> wrapped, T defaultValue) {
            this.wrapped = wrapped;
            this.defaultValue = defaultValue;
        }

        @Override public T get() {
            try {
                return wrapped.get();
            } catch (IllegalStateException e) {
                return defaultValue;
            }
        }
        @Override public void set(T value) { wrapped.set(value); }
        @Override public T getDefault() { return defaultValue; }
    }

    static {
        // ======== Client config (rendering, shaders, visual settings) ========
        ModConfigSpec.Builder cb = new ModConfigSpec.Builder();

        // -- Rendering --
        cb.comment("Rendering optimization settings").push("rendering");
        var enableChunkOpt = cb.comment("Enable optimized chunk rendering (Sodium-like batching)")
                .define("enableChunkOptimization", true);
        var enableCompactVertex = cb.comment("Use compact 20-byte vertex format instead of vanilla 32-byte")
                .define("enableCompactVertexFormat", true);
        var enableBatchedEntity = cb.comment("Enable batched entity rendering to reduce draw calls")
                .define("enableBatchedEntityRendering", true);
        var maxChunkRebuild = cb.comment("Maximum threads for chunk rebuild (0 = auto)")
                .defineInRange("maxChunkRebuildThreads", 0, 0, 16);
        cb.pop();
        RENDERING = new RenderingConfig(
                new ForgeConfigVal<>(enableChunkOpt, true),
                new ForgeConfigVal<>(enableCompactVertex, true),
                new ForgeConfigVal<>(enableBatchedEntity, true),
                new ForgeConfigVal<>(maxChunkRebuild, 0));

        // -- Shader --
        cb.comment("Shader pipeline settings").push("shader");
        var enableShaders = cb.comment("Enable shader pack support (Iris-like)")
                .define("enableShaders", false);
        var shaderPackName = cb.comment("Active shader pack name (empty = internal shaders)")
                .define("shaderPackName", "");
        var enableShadowPass = cb.comment("Enable shadow rendering pass")
                .define("enableShadowPass", true);
        var shadowMapRes = cb.comment("Shadow map resolution")
                .defineInRange("shadowMapResolution", 1024, 256, 8192);
        var patchGL41 = cb.comment("Automatically patch shader packs for OpenGL 4.1 compatibility (macOS)")
                .define("patchGL41Compatibility", true);
        cb.pop();
        SHADER = new ShaderConfig(
                new ForgeConfigVal<>(enableShaders, false),
                new ForgeConfigVal<>(shaderPackName, ""),
                new ForgeConfigVal<>(enableShadowPass, true),
                new ForgeConfigVal<>(shadowMapRes, 1024),
                new ForgeConfigVal<>(patchGL41, true));

        // -- Culling --
        cb.comment("Culling optimization settings").push("culling");
        var enableFrustum = cb.comment("Enable frustum culling for chunks")
                .define("enableFrustumCulling", true);
        var enableOcclusion = cb.comment("Enable graph-based occlusion culling (Sodium-style)")
                .define("enableOcclusionCulling", true);
        var enableEntityCull = cb.comment("Enable entity frustum and distance culling")
                .define("enableEntityCulling", true);
        var enableParticleCull = cb.comment("Enable particle distance and frustum culling")
                .define("enableParticleCulling", true);
        var enableLeafCull = cb.comment("Enable leaf block internal face culling")
                .define("enableLeafCulling", true);
        var enableBlockEntityCull = cb.comment("Enable block entity culling")
                .define("enableBlockEntityCulling", true);
        var entityCullDist = cb.comment("Maximum distance for entity rendering (blocks)")
                .defineInRange("entityCullingDistance", 64.0, 16.0, 256.0);
        cb.pop();
        CULLING = new CullingConfig(
                new ForgeConfigVal<>(enableFrustum, true),
                new ForgeConfigVal<>(enableOcclusion, true),
                new ForgeConfigVal<>(enableEntityCull, true),
                new ForgeConfigVal<>(enableParticleCull, true),
                new ForgeConfigVal<>(enableLeafCull, true),
                new ForgeConfigVal<>(enableBlockEntityCull, true),
                new ForgeConfigVal<>(entityCullDist, 64.0));

        // -- LOD --
        cb.comment("Level of Detail (Distant Horizons-like) settings").push("lod");
        var enableLod = cb.comment("Enable LOD rendering for distant chunks")
                .define("enableLod", false);
        var lodRenderDist = cb.comment("LOD render distance in chunks (beyond vanilla render distance)")
                .defineInRange("lodRenderDistance", 128, 32, 512);
        var lodDetail = cb.comment("LOD mesh detail level: FULL, HALF, QUARTER, MINIMAL")
                .defineEnum("lodDetail", LodConfig.LodDetail.HALF);
        var enableLodDb = cb.comment("Persist LOD data to SQLite database per dimension")
                .define("enableLodDatabase", true);
        cb.pop();
        LOD = new LodConfig(
                new ForgeConfigVal<>(enableLod, false),
                new ForgeConfigVal<>(lodRenderDist, 128),
                new ForgeConfigVal<>(lodDetail, LodConfig.LodDetail.HALF),
                new ForgeConfigVal<>(enableLodDb, true));

        // -- CTM --
        cb.comment("Connected Textures & HD Texture settings").push("ctm");
        var enableCtm = cb.comment("Enable Connected Textures (OptiFine CTM compatible)")
                .define("enableCtm", true);
        var enableHdTex = cb.comment("Enable HD texture support (higher than 16x16 resolution)")
                .define("enableHdTextures", true);
        var maxTexRes = cb.comment("Maximum texture resolution to load (e.g., 512 = 512x512)")
                .defineInRange("maxTextureResolution", 512, 16, 2048);
        var enableOverlay = cb.comment("Enable CTM overlay method (more complex, may reduce performance)")
                .define("enableOverlayMethod", true);
        var genMipmaps = cb.comment("Generate mipmaps for HD textures")
                .define("generateMipmaps", true);
        cb.pop();
        CTM = new CtmConfig(
                new ForgeConfigVal<>(enableCtm, true),
                new ForgeConfigVal<>(enableHdTex, true),
                new ForgeConfigVal<>(maxTexRes, 512),
                new ForgeConfigVal<>(enableOverlay, true),
                new ForgeConfigVal<>(genMipmaps, true));

        // -- Apple Silicon --
        cb.comment("Apple Silicon specific optimizations (only active on Apple Silicon Macs)").push("apple_silicon");
        var enableTbdr = cb.comment("Enable TBDR (Tile-Based Deferred Rendering) hints for Apple GPU")
                .define("enableTbdrOptimization", true);
        var enableUnifiedMem = cb.comment("Optimize for unified memory architecture (reduce CPU-GPU copies)")
                .define("enableUnifiedMemoryOptimization", true);
        var enableFrontToBack = cb.comment("Sort opaque geometry front-to-back for better early-Z on tile-based GPU")
                .define("enableFrontToBackSorting", true);
        cb.pop();
        APPLE_SILICON = new AppleSiliconConfig(
                new ForgeConfigVal<>(enableTbdr, true),
                new ForgeConfigVal<>(enableUnifiedMem, true),
                new ForgeConfigVal<>(enableFrontToBack, true));

        CLIENT_SPEC = cb.build();

        // ======== Common config (memory, performance, threading) ========
        ModConfigSpec.Builder sb = new ModConfigSpec.Builder();

        // -- Memory --
        sb.comment("Memory optimization settings (FerriteCore-like)").push("memory");
        var enableMemOpt = sb.comment("Master switch for memory optimizations")
                .define("enableMemoryOptimization", true);
        var enableBlockStateOpt = sb.comment("Optimize BlockState neighbor table storage (~600MB reduction)")
                .define("enableBlockStateOptimization", true);
        var enableModelDedup = sb.comment("Deduplicate multipart baked model data")
                .define("enableModelDeduplication", true);
        var enableQuadDedup = sb.comment("Share identical BakedQuad vertex data across models")
                .define("enableQuadDeduplication", true);
        var enableLazyNbt = sb.comment("Lazily initialize NBT compound tags")
                .define("enableLazyNbt", true);
        sb.pop();
        MEMORY = new MemoryConfig(
                new ForgeConfigVal<>(enableMemOpt, true),
                new ForgeConfigVal<>(enableBlockStateOpt, true),
                new ForgeConfigVal<>(enableModelDedup, true),
                new ForgeConfigVal<>(enableQuadDedup, true),
                new ForgeConfigVal<>(enableLazyNbt, true));

        // -- Performance --
        sb.comment("Performance optimization settings (ModernFix/ImmediatelyFast-like)").push("performance");
        var enableDynModel = sb.comment("Enable lazy/dynamic model loading to reduce startup time")
                .define("enableDynamicModelLoading", true);
        var modelCacheSize = sb.comment("Maximum number of models to keep in LRU cache")
                .defineInRange("modelCacheSize", 1024, 128, 8192);
        var enableDynFps = sb.comment("Reduce FPS when game window is not focused")
                .define("enableDynamicFps", true);
        var unfocusedFps = sb.comment("FPS limit when window is not focused")
                .defineInRange("unfocusedFpsLimit", 15, 1, 60);
        var minimizedFps = sb.comment("FPS limit when window is minimized")
                .defineInRange("minimizedFpsLimit", 1, 0, 15);
        sb.pop();
        PERFORMANCE = new PerformanceConfig(
                new ForgeConfigVal<>(enableDynModel, true),
                new ForgeConfigVal<>(modelCacheSize, 1024),
                new ForgeConfigVal<>(enableDynFps, true),
                new ForgeConfigVal<>(unfocusedFps, 15),
                new ForgeConfigVal<>(minimizedFps, 1));

        // -- Threading --
        sb.comment("Threading and parallelism settings").push("threading");
        var renderThreads = sb.comment("Number of render/chunk build threads (0 = auto-detect based on CPU)")
                .defineInRange("renderThreadCount", 0, 0, 32);
        var ioThreads = sb.comment("Number of I/O threads for chunk loading/saving (0 = auto-detect)")
                .defineInRange("ioThreadCount", 0, 0, 16);
        var enableAppleScheduling = sb.comment("Enable P/E core aware scheduling on Apple Silicon")
                .define("enableAppleSiliconScheduling", true);
        var enableParallelChunk = sb.comment("Enable parallel chunk generation")
                .define("enableParallelChunkGeneration", true);
        sb.pop();
        THREADING = new ThreadingConfig(
                new ForgeConfigVal<>(renderThreads, 0),
                new ForgeConfigVal<>(ioThreads, 0),
                new ForgeConfigVal<>(enableAppleScheduling, true),
                new ForgeConfigVal<>(enableParallelChunk, true));

        COMMON_SPEC = sb.build();
    }

    private ForgeConfigBridge() {}

    public static void register(ModContainer modContainer) {
        modContainer.registerConfig(ModConfig.Type.CLIENT, CLIENT_SPEC, "novacraft-client.toml");
        modContainer.registerConfig(ModConfig.Type.COMMON, COMMON_SPEC, "novacraft-common.toml");
    }
}
