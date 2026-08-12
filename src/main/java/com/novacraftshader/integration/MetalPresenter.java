package com.novacraftshader.integration;

import com.novacraftshader.graphics.SkyGrid;
import com.novacraftshader.metal.MetalBridge;
import com.novacraftshader.platform.MacObjC;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWNativeCocoa;
import org.lwjgl.system.MemoryUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.IntBuffer;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The Native Metal backend's first replayed pass (unified plan B3).
 *
 * <p>Draws the same screen-space sky the Vulkan presenter draws -- same
 * {@link SkyGrid}, same camera rays, same colours -- but through the native
 * bridge: an MSL pipeline, a shared-storage {@code MTLBuffer} the grid is
 * written into each frame, and one render encoder per frame ending in
 * {@code presentDrawable}. MoltenVK is nowhere in this path; the point is to
 * prove the encoder replay works end to end before terrain follows.
 *
 * <p>Presentation discipline carries over from the Vulkan presenter where it
 * applies: {@code displaySyncEnabled} off so {@code nextDrawable} does not
 * pace the game, present pacing when vsync is asked for, resize by per-frame
 * size polling. Depth, mirrors and the other passes stay on the Vulkan
 * backend until the Metal encoder surface grows to carry them.
 */
public final class MetalPresenter {

    private static final Logger LOGGER = LoggerFactory.getLogger(MetalPresenter.class);

    private static final int FAILURE_LIMIT = 10;

    /** GL clip -> Metal clip: z compresses to [0,1]; y stays up, no flip. */
    private static final org.joml.Matrix4f METAL_CLIP_FIX = new org.joml.Matrix4f(
            1f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f,
            0f, 0f, 0.5f, 0f,
            0f, 0f, 0.5f, 1f);

    private boolean initialized;
    private boolean broken;
    private long metalLayer;
    private long skyPipeline;
    private long vertexBuffer;
    private long vertexContents;
    private long depthTexture;
    private int depthWidth;
    private int depthHeight;
    private long sodiumOpaquePipeline;
    private long sodiumTranslucentPipeline;
    private long vanillaOpaquePipeline;
    private long vanillaTranslucentPipeline;
    private final int[] singleCount = new int[1];
    private static final int[] SINGLE_ZERO = {0};
    private long depthWriteState;
    private long depthNoWriteState;
    private long atlasTexture;
    private int atlasWidth;
    private int atlasHeight;
    private java.nio.ByteBuffer atlasScratch;
    private long lightmapTexture;
    private int lightmapWidth;
    private int lightmapHeight;
    private java.nio.ByteBuffer lightmapScratch;
    private java.nio.ByteBuffer constants;
    private final long[] immediatePipelines =
            new long[com.novacraftshader.core.EntityPipeline.Kind.values().length];
    private long depthDisabledState;
    private long samplerRepeat;
    private long samplerClamp;
    private java.nio.ByteBuffer immediateConstants;
    private long frames;
    private long terrainBatchesLastFrame;
    private long immediateDrawsLastFrame;
    private final float[] gridFloats = new float[SkyGrid.FLOAT_COUNT];
    private int layerWidth;
    private int layerHeight;
    private float layerScale = 1f;

    private int consecutiveFailures;
    private volatile String lastError;
    private long presented;
    private long skipped;
    private long lastPresentNanos;
    private long refreshIntervalNanos;

    /** One game frame. Render thread only, via {@link VulkanWindowMode#flip}. */
    public void frame() {
        if (broken) {
            return;
        }
        String failure;
        try {
            failure = frameOnce();
        } catch (Throwable t) {
            LOGGER.error("The Metal presenter threw", t);
            failure = t.toString();
        }
        if (failure == null) {
            presented++;
            consecutiveFailures = 0;
            return;
        }
        if (failure.isEmpty()) {
            skipped++;
            return;
        }
        lastError = failure;
        consecutiveFailures++;
        if (consecutiveFailures >= FAILURE_LIMIT) {
            broken = true;
            LOGGER.error("Metal presenter: {} consecutive failures, last: {}. "
                    + "The window stops updating; the game keeps running on the "
                    + "shadow GL context.", FAILURE_LIMIT, failure);
            VulkanWindowMode.recordFailure(failure);
        }
    }

    public Map<String, Object> report() {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("backend", "metal");
        report.put("initialized", initialized);
        report.put("broken", broken);
        report.put("presentedFrames", presented);
        report.put("skippedFrames", skipped);
        report.put("terrainBatchesLastFrame", terrainBatchesLastFrame);
        report.put("immediateDrawsLastFrame", immediateDrawsLastFrame);
        report.put("sodiumTerrain", SodiumTerrainMirror.report());
        report.put("terrain", TerrainMirror.report());
        report.put("immediate", ImmediateMirror.report());
        report.put("surfaceSize", initialized
                ? Math.round(layerWidth * layerScale) + "x"
                        + Math.round(layerHeight * layerScale)
                : null);
        report.put("lastError", lastError);
        return report;
    }

    /** Release native objects. Render thread only. */
    public void close() {
        for (long handle : new long[]{depthTexture, sodiumOpaquePipeline,
                sodiumTranslucentPipeline, vanillaOpaquePipeline,
                vanillaTranslucentPipeline, depthWriteState, depthNoWriteState,
                depthDisabledState, samplerRepeat, samplerClamp,
                atlasTexture, lightmapTexture}) {
            if (handle != 0) {
                MetalBridge.release(handle);
            }
        }
        for (int i = 0; i < immediatePipelines.length; i++) {
            if (immediatePipelines[i] != 0) {
                MetalBridge.release(immediatePipelines[i]);
                immediatePipelines[i] = 0;
            }
        }
        depthDisabledState = 0;
        samplerRepeat = 0;
        samplerClamp = 0;
        depthTexture = 0;
        sodiumOpaquePipeline = 0;
        sodiumTranslucentPipeline = 0;
        vanillaOpaquePipeline = 0;
        vanillaTranslucentPipeline = 0;
        depthWriteState = 0;
        depthNoWriteState = 0;
        atlasTexture = 0;
        lightmapTexture = 0;
        if (constants != null) {
            MemoryUtil.memFree(constants);
            constants = null;
        }
        if (immediateConstants != null) {
            MemoryUtil.memFree(immediateConstants);
            immediateConstants = null;
        }
        if (atlasScratch != null) {
            MemoryUtil.memFree(atlasScratch);
            atlasScratch = null;
        }
        if (lightmapScratch != null) {
            MemoryUtil.memFree(lightmapScratch);
            lightmapScratch = null;
        }
        if (vertexBuffer != 0) {
            MetalBridge.release(vertexBuffer);
            vertexBuffer = 0;
        }
        if (skyPipeline != 0) {
            MetalBridge.release(skyPipeline);
            skyPipeline = 0;
        }
        if (metalLayer != 0) {
            MacObjC.send(metalLayer, MacObjC.sel("removeFromSuperlayer"));
            MacObjC.send(metalLayer, MacObjC.sel("release"));
            metalLayer = 0;
        }
        initialized = false;
    }

    // ---- per frame ----

    private String frameOnce() {
        long window = VulkanWindowMode.visibleWindow();
        if (window == 0) {
            return "";
        }

        int width;
        int height;
        float scale;
        try (org.lwjgl.system.MemoryStack stack =
                     org.lwjgl.system.MemoryStack.stackPush()) {
            IntBuffer pWidth = stack.mallocInt(1);
            IntBuffer pHeight = stack.mallocInt(1);
            GLFW.glfwGetWindowSize(window, pWidth, pHeight);
            width = pWidth.get(0);
            height = pHeight.get(0);
            java.nio.FloatBuffer pScale = stack.mallocFloat(1);
            java.nio.FloatBuffer pScaleY = stack.mallocFloat(1);
            GLFW.glfwGetWindowContentScale(window, pScale, pScaleY);
            scale = Math.max(1f, pScale.get(0));
        }
        if (width <= 0 || height <= 0) {
            return "";
        }

        if (!initialized) {
            String failure = initialize(window, width, height, scale);
            if (failure != null) {
                return failure;
            }
        } else if (width != layerWidth || height != layerHeight
                || scale != layerScale) {
            MacObjC.sendRect(metalLayer, MacObjC.sel("setFrame:"), 0, 0, width, height);
            MacObjC.sendDouble(metalLayer, MacObjC.sel("setContentsScale:"), scale);
            MacObjC.sendSize(metalLayer, MacObjC.sel("setDrawableSize:"),
                    width * (double) scale, height * (double) scale);
            layerWidth = width;
            layerHeight = height;
            layerScale = scale;
        }

        // Pace presents to the refresh rate unconditionally: the screen shows
        // no more either way, and presenting faster starves the drawable pool
        // and turns nextDrawable into an intermittent block (measured as
        // 1% low 8.5 fps on the game thread).
        if (refreshIntervalNanos == 0) {
            org.lwjgl.glfw.GLFWVidMode mode = GLFW.glfwGetVideoMode(
                    GLFW.glfwGetPrimaryMonitor());
            int refresh = mode == null ? 60 : Math.max(30, mode.refreshRate());
            refreshIntervalNanos = 1_000_000_000L / refresh;
        }
        long now = System.nanoTime();
        if (now - lastPresentNanos < refreshIntervalNanos) {
            return "";
        }
        lastPresentNanos = now;

        frames++;
        ensureDepthTexture(Math.round(width * scale), Math.round(height * scale));
        refreshTextures();
        writeSkyVertices(width, height);

        long context = MetalBridge.beginFrame(metalLayer, depthTexture);
        if (context == 0) {
            return "";
        }
        MetalBridge.encodeSkyPass(context, skyPipeline, depthWriteState,
                vertexBuffer, SkyGrid.VERTEX_COUNT);
        // The Vulkan graph's order: opaque terrain, then world entities so
        // translucent water can veil them, then the rest (particles, GUI).
        terrainBatchesLastFrame = 0;
        immediateDrawsLastFrame = 0;
        encodeVanillaTerrain(context, false);
        encodeSodiumTerrain(context, false);
        encodeImmediate(context, true);
        encodeVanillaTerrain(context, true);
        encodeSodiumTerrain(context, true);
        encodeImmediate(context, false);
        MetalBridge.endFrame(context);
        return null;
    }

    /** Replay the immediate mirror: world entities first, the rest later. */
    private void encodeImmediate(long context, boolean worldPhase) {
        if (lightmapTexture == 0 || !ImmediateMirror.isMetalMode()) {
            return;
        }
        java.util.List<ImmediateMirror.Draw> draws = ImmediateMirror.draws();
        long[] arena = ImmediateMirror.metalArena();
        long quadIndices = SodiumTerrainMirror.metalQuadIndexBuffer();
        if (draws.isEmpty() || arena == null || quadIndices == 0) {
            return;
        }
        org.joml.Matrix4f mvp = new org.joml.Matrix4f();
        for (ImmediateMirror.Draw draw : draws) {
            com.novacraftshader.core.EntityPipeline.Kind kind = draw.kind();
            boolean isWorldEntity =
                    kind == com.novacraftshader.core.EntityPipeline.Kind.ENTITY
                    || kind == com.novacraftshader.core.EntityPipeline
                            .Kind.ENTITY_TRANSLUCENT
                    || kind == com.novacraftshader.core.EntityPipeline
                            .Kind.TEXT_WORLD;
            if (isWorldEntity != worldPhase) {
                continue;
            }
            long texture = 0;
            long sampler = 0;
            if (kind != com.novacraftshader.core.EntityPipeline.Kind.GUI_COLOR) {
                long[] mirrored = ImmediateMirror.metalTexture(draw.textureGlId());
                if (mirrored == null) {
                    continue;
                }
                texture = mirrored[0];
                sampler = mirrored[3] != 0 ? samplerClamp : samplerRepeat;
            }
            long overlay = 0;
            if (draw.overlayGlId() != 0) {
                long[] mirroredOverlay =
                        ImmediateMirror.metalTexture(draw.overlayGlId());
                if (mirroredOverlay != null) {
                    overlay = mirroredOverlay[0];
                }
            }
            mvp.set(METAL_CLIP_FIX).mul(draw.projection()).mul(draw.modelView());
            mvp.get(0, immediateConstants);
            immediateConstants.putFloat(64, draw.red())
                    .putFloat(68, draw.green())
                    .putFloat(72, draw.blue())
                    .putFloat(76, draw.alpha());
            MetalBridge.encodeImmediateDraw(context,
                    immediatePipelines[kind.ordinal()], immediateDepthState(kind),
                    arena[0], draw.arenaOffset(), quadIndices, draw.indexCount(),
                    texture, lightmapTexture, overlay, sampler,
                    MemoryUtil.memAddress(immediateConstants), 80);
            immediateDrawsLastFrame++;
        }
    }

    /** The same depth policy the Vulkan EntityPipeline bakes per kind. */
    private long immediateDepthState(com.novacraftshader.core.EntityPipeline.Kind kind) {
        return switch (kind) {
            case ENTITY -> depthWriteState;
            case ENTITY_TRANSLUCENT, PARTICLE, TEXT_WORLD -> depthNoWriteState;
            default -> depthDisabledState;
        };
    }

    /**
     * Replay the vanilla terrain passes (solid, both cutouts, translucent)
     * from TerrainMirror, one draw per visible section, through the same
     * batch encode as Sodium with a single-entry draw list. Empty whenever
     * Sodium is rendering the terrain instead.
     */
    private void encodeVanillaTerrain(long context, boolean translucentPhase) {
        if (atlasTexture == 0 || lightmapTexture == 0
                || !TerrainMirror.isMetalMode()) {
            return;
        }
        java.util.List<TerrainMirror.Pass> passes = TerrainMirror.passes();
        long quadIndices = SodiumTerrainMirror.metalQuadIndexBuffer();
        if (passes.isEmpty() || quadIndices == 0) {
            return;
        }
        long pipeline = translucentPhase ? vanillaTranslucentPipeline
                : vanillaOpaquePipeline;
        long depthState = translucentPhase ? depthNoWriteState : depthWriteState;
        org.joml.Matrix4f base = new org.joml.Matrix4f();
        org.joml.Matrix4f model = new org.joml.Matrix4f();
        for (TerrainMirror.Pass pass : passes) {
            if (pass.translucent() != translucentPhase) {
                continue;
            }
            base.set(METAL_CLIP_FIX).mul(pass.projection()).mul(pass.view());
            for (TerrainMirror.SectionDraw section : pass.sections()) {
                long[] mesh = TerrainMirror.metalMesh(section.key());
                if (mesh == null) {
                    continue;
                }
                base.translate(section.offsetX(), section.offsetY(),
                        section.offsetZ(), model);
                model.get(0, constants);
                constants.putFloat(64, section.offsetX())
                        .putFloat(68, section.offsetY())
                        .putFloat(72, section.offsetZ())
                        .putFloat(76, 0f)
                        .putFloat(80, pass.fogColor()[0])
                        .putFloat(84, pass.fogColor()[1])
                        .putFloat(88, pass.fogColor()[2])
                        .putFloat(92, pass.fogColor()[3])
                        .putFloat(96, pass.fogStart())
                        .putFloat(100, pass.fogEnd())
                        .putFloat(104, pass.fogShape())
                        .putFloat(108, 0f);
                singleCount[0] = (int) mesh[2];
                MetalBridge.encodeSodiumBatch(context, pipeline, depthState,
                        mesh[0], quadIndices, atlasTexture, lightmapTexture,
                        MemoryUtil.memAddress(constants), 112,
                        singleCount, SINGLE_ZERO, SINGLE_ZERO);
                terrainBatchesLastFrame++;
            }
        }
    }

    /** Replay the mirrored Sodium batches for one phase. */
    private void encodeSodiumTerrain(long context, boolean translucent) {
        if (atlasTexture == 0 || lightmapTexture == 0
                || !SodiumTerrainMirror.isMetalMode()) {
            return;
        }
        java.util.List<SodiumTerrainMirror.RegionBatch> batches =
                SodiumTerrainMirror.batches();
        long quadIndices = SodiumTerrainMirror.metalQuadIndexBuffer();
        if (batches.isEmpty()) {
            return;
        }
        org.joml.Matrix4f mvp = new org.joml.Matrix4f();
        long pipeline = translucent ? sodiumTranslucentPipeline
                : sodiumOpaquePipeline;
        long depthState = translucent ? depthNoWriteState : depthWriteState;
        for (SodiumTerrainMirror.RegionBatch batch : batches) {
            if (batch.translucent() != translucent) {
                continue;
            }
            long[] arena = SodiumTerrainMirror.metalArena(batch.bufferHandle());
            if (arena == null) {
                continue;
            }
            long indexBuffer = translucent
                    ? indexArenaBuffer(batch.indexBufferHandle())
                    : quadIndices;
            if (indexBuffer == 0) {
                continue;
            }
            mvp.set(METAL_CLIP_FIX).mul(batch.projection()).mul(batch.modelView());
            mvp.get(0, constants);
            constants.putFloat(64, batch.offsetX())
                    .putFloat(68, batch.offsetY())
                    .putFloat(72, batch.offsetZ())
                    .putFloat(76, 0f)
                    .putFloat(80, batch.fogColor()[0])
                    .putFloat(84, batch.fogColor()[1])
                    .putFloat(88, batch.fogColor()[2])
                    .putFloat(92, batch.fogColor()[3])
                    .putFloat(96, batch.fogStart())
                    .putFloat(100, batch.fogEnd())
                    .putFloat(104, batch.fogShape())
                    .putFloat(108, 0f);
            MetalBridge.encodeSodiumBatch(context, pipeline, depthState,
                    arena[0], indexBuffer, atlasTexture, lightmapTexture,
                    MemoryUtil.memAddress(constants), 112,
                    batch.indexCounts(), batch.firstIndices(),
                    batch.baseVertices());
            terrainBatchesLastFrame++;
        }
    }

    private long indexArenaBuffer(int handle) {
        long[] arena = SodiumTerrainMirror.metalArena(handle);
        return arena == null ? 0 : arena[0];
    }

    /** The depth texture follows the drawable's pixel size. */
    private void ensureDepthTexture(int pixelWidth, int pixelHeight) {
        if (depthTexture != 0 && pixelWidth == depthWidth
                && pixelHeight == depthHeight) {
            return;
        }
        if (depthTexture != 0) {
            // Command buffers retain the textures they reference, so the old
            // one may be released as soon as it is no longer encoded.
            MetalBridge.release(depthTexture);
        }
        depthTexture = MetalBridge.createDepthTexture(pixelWidth, pixelHeight);
        depthWidth = pixelWidth;
        depthHeight = pixelHeight;
    }

    /**
     * The block atlas (every 4th frame -- sprite animations) and the lightmap
     * (every frame -- time of day) come across from the shadow GL context by
     * readback, exactly as the Vulkan mirrors do.
     */
    private void refreshTextures() {
        int atlasGlId = 0;
        try {
            atlasGlId = Minecraft.getInstance().getTextureManager()
                    .getTexture(net.minecraft.client.renderer.texture.TextureAtlas
                            .LOCATION_BLOCKS).getId();
        } catch (Throwable ignored) {
            // Not stitched yet; try again next frame.
        }
        if (atlasGlId != 0 && (atlasTexture == 0 || frames % 4 == 0)) {
            int[] size = new int[2];
            java.nio.ByteBuffer pixels = readGlTexture(atlasGlId, size,
                    atlasScratch, atlasWidth, atlasHeight);
            if (pixels != null) {
                atlasScratch = pixels;
                if (atlasTexture == 0 || size[0] != atlasWidth
                        || size[1] != atlasHeight) {
                    if (atlasTexture != 0) {
                        MetalBridge.release(atlasTexture);
                    }
                    atlasTexture = MetalBridge.createRgbaTexture(size[0], size[1]);
                    atlasWidth = size[0];
                    atlasHeight = size[1];
                }
                MetalBridge.textureUpload(atlasTexture, size[0], size[1],
                        MemoryUtil.memAddress(pixels));
            }
        }

        int lightmapGlId = TerrainMirror.lightmapGlIdRaw();
        if (lightmapGlId != 0) {
            int[] size = new int[2];
            java.nio.ByteBuffer pixels = readGlTexture(lightmapGlId, size,
                    lightmapScratch, lightmapWidth, lightmapHeight);
            if (pixels != null) {
                lightmapScratch = pixels;
                if (lightmapTexture == 0 || size[0] != lightmapWidth
                        || size[1] != lightmapHeight) {
                    if (lightmapTexture != 0) {
                        MetalBridge.release(lightmapTexture);
                    }
                    lightmapTexture = MetalBridge.createRgbaTexture(size[0], size[1]);
                    lightmapWidth = size[0];
                    lightmapHeight = size[1];
                }
                MetalBridge.textureUpload(lightmapTexture, size[0], size[1],
                        MemoryUtil.memAddress(pixels));
            }
        }
    }

    /** Read a GL texture's level 0 as RGBA. Returns the (reusable) scratch. */
    private static java.nio.ByteBuffer readGlTexture(int glId, int[] sizeOut,
                                                     java.nio.ByteBuffer scratch,
                                                     int lastWidth, int lastHeight) {
        int previous = org.lwjgl.opengl.GL11.glGetInteger(
                org.lwjgl.opengl.GL11.GL_TEXTURE_BINDING_2D);
        try {
            org.lwjgl.opengl.GL11.glBindTexture(
                    org.lwjgl.opengl.GL11.GL_TEXTURE_2D, glId);
            int width = org.lwjgl.opengl.GL11.glGetTexLevelParameteri(
                    org.lwjgl.opengl.GL11.GL_TEXTURE_2D, 0,
                    org.lwjgl.opengl.GL11.GL_TEXTURE_WIDTH);
            int height = org.lwjgl.opengl.GL11.glGetTexLevelParameteri(
                    org.lwjgl.opengl.GL11.GL_TEXTURE_2D, 0,
                    org.lwjgl.opengl.GL11.GL_TEXTURE_HEIGHT);
            if (width <= 0 || height <= 0) {
                return null;
            }
            sizeOut[0] = width;
            sizeOut[1] = height;
            java.nio.ByteBuffer pixels = scratch;
            if (pixels == null || width != lastWidth || height != lastHeight) {
                if (pixels != null) {
                    MemoryUtil.memFree(pixels);
                }
                pixels = MemoryUtil.memAlloc(width * height * 4);
            }
            org.lwjgl.opengl.GL11.glGetTexImage(
                    org.lwjgl.opengl.GL11.GL_TEXTURE_2D, 0,
                    org.lwjgl.opengl.GL11.GL_RGBA,
                    org.lwjgl.opengl.GL11.GL_UNSIGNED_BYTE, pixels);
            return pixels;
        } finally {
            org.lwjgl.opengl.GL11.glBindTexture(
                    org.lwjgl.opengl.GL11.GL_TEXTURE_2D, previous);
        }
    }

    private void writeSkyVertices(int width, int height) {
        Quaternionf rotation = new Quaternionf();
        float fov = 70f;
        float[] sky = {0.05f, 0.05f, 0.08f};
        float[] horizon = {0.05f, 0.05f, 0.08f};
        float[] below = {0.05f, 0.05f, 0.08f};

        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.level != null && mc.gameRenderer != null) {
            Camera camera = mc.gameRenderer.getMainCamera();
            rotation.set(camera.rotation());
            try {
                fov = mc.options.fov().get();
            } catch (Throwable ignored) {
                // The default stands if the option is unavailable this early.
            }
            Vec3 skyColor = mc.level.getSkyColor(camera.getPosition(),
                    mc.getTimer().getGameTimeDeltaPartialTick(false));
            sky = new float[]{(float) skyColor.x, (float) skyColor.y, (float) skyColor.z};
            float haze = Math.min(1f, 0.3f + (sky[0] + sky[1] + sky[2]) / 3f);
            horizon = new float[]{
                    sky[0] * 0.75f + 0.25f * haze,
                    sky[1] * 0.75f + 0.25f * haze,
                    sky[2] * 0.75f + 0.25f * haze};
            below = new float[]{sky[0] * 0.2f, sky[1] * 0.2f, sky[2] * 0.2f};
        }

        SkyGrid.build(gridFloats, rotation, fov, width / (float) height,
                sky, horizon, below);
        MemoryUtil.memFloatBuffer(vertexContents, SkyGrid.FLOAT_COUNT)
                .put(0, gridFloats);
    }

    // ---- setup ----

    private String initialize(long window, int width, int height, float scale) {
        if (!MetalBridge.ensureLoaded()) {
            return "The native Metal bridge did not load; see the log.";
        }

        long layerClass = MacObjC.classIn("com.apple.QuartzCore", "CAMetalLayer");
        if (layerClass == 0) {
            return "CAMetalLayer could not be resolved from QuartzCore.";
        }
        long nsWindow = GLFWNativeCocoa.glfwGetCocoaWindow(window);
        if (nsWindow == 0) {
            return "The game window has no NSWindow.";
        }
        long contentView = MacObjC.send(nsWindow, MacObjC.sel("contentView"));
        if (contentView == 0) {
            return "The game window has no content view.";
        }
        long backingLayer = MacObjC.send(contentView, MacObjC.sel("layer"));
        if (backingLayer == 0) {
            MacObjC.send(contentView, MacObjC.sel("setWantsLayer:"), 1L);
            backingLayer = MacObjC.send(contentView, MacObjC.sel("layer"));
            if (backingLayer == 0) {
                return "The content view has no backing layer to attach to.";
            }
        }

        metalLayer = MacObjC.allocInit(layerClass);
        if (metalLayer == 0) {
            return "CAMetalLayer could not be created.";
        }
        // Without a device the layer vends no drawables; MoltenVK does this
        // for its swapchains, here it is ours to do.
        MacObjC.send(metalLayer, MacObjC.sel("setDevice:"), MetalBridge.deviceHandle());
        MacObjC.send(metalLayer, MacObjC.sel("setDisplaySyncEnabled:"), 0L);
        MacObjC.send(metalLayer, MacObjC.sel("setAutoresizingMask:"), 18L);
        MacObjC.sendRect(metalLayer, MacObjC.sel("setFrame:"), 0, 0, width, height);
        MacObjC.sendDouble(metalLayer, MacObjC.sel("setContentsScale:"), scale);
        MacObjC.sendSize(metalLayer, MacObjC.sel("setDrawableSize:"),
                width * (double) scale, height * (double) scale);
        MacObjC.send(backingLayer, MacObjC.sel("addSublayer:"), metalLayer);

        skyPipeline = MetalBridge.skyPipeline();
        if (skyPipeline == 0) {
            return "The Metal sky pipeline did not compile; see the log.";
        }
        vertexBuffer = MetalBridge.createSharedBuffer(
                (long) SkyGrid.FLOAT_COUNT * Float.BYTES);
        if (vertexBuffer == 0) {
            return "The Metal vertex buffer could not be created.";
        }
        vertexContents = MetalBridge.bufferContents(vertexBuffer);
        sodiumOpaquePipeline = MetalBridge.createSodiumPipeline(false);
        sodiumTranslucentPipeline = MetalBridge.createSodiumPipeline(true);
        if (sodiumOpaquePipeline == 0 || sodiumTranslucentPipeline == 0) {
            return "The Metal chunk pipelines did not compile; see the log.";
        }
        vanillaOpaquePipeline = MetalBridge.createTerrainPipeline(false);
        vanillaTranslucentPipeline = MetalBridge.createTerrainPipeline(true);
        if (vanillaOpaquePipeline == 0 || vanillaTranslucentPipeline == 0) {
            return "The Metal vanilla terrain pipelines did not compile; see the log.";
        }
        depthWriteState = MetalBridge.createDepthState(true, true);
        depthNoWriteState = MetalBridge.createDepthState(false, true);
        depthDisabledState = MetalBridge.createDepthState(false, false);
        for (com.novacraftshader.core.EntityPipeline.Kind kind
                : com.novacraftshader.core.EntityPipeline.Kind.values()) {
            immediatePipelines[kind.ordinal()] =
                    MetalBridge.createImmediatePipeline(kind.ordinal());
            if (immediatePipelines[kind.ordinal()] == 0) {
                return "The Metal immediate pipeline for " + kind
                        + " did not compile; see the log.";
            }
        }
        samplerRepeat = MetalBridge.createSamplerState(false);
        samplerClamp = MetalBridge.createSamplerState(true);
        constants = MemoryUtil.memAlloc(112);
        immediateConstants = MemoryUtil.memAlloc(80);

        layerWidth = width;
        layerHeight = height;
        layerScale = scale;
        initialized = true;
        LOGGER.info("Native Metal presenter up: {}x{} points at {}x scale. The game "
                + "window is now drawn by Metal, no MoltenVK in the path.",
                width, height, scale);
        return null;
    }
}
