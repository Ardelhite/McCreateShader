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

    // ---- GPU frustum culling + indirect draw (B4). The vanilla sections go
    // through one compute cull that encodes an indirect command buffer; the
    // render pass replays each phase with a single executeCommands call. When
    // any piece fails to build, the per-draw loop below remains the path.
    private static final int ICB_CAPACITY = 8192;
    private static final int DRAW_REF_BYTES = 64;
    private static final int ICB_CONSTANT_BYTES = 128;
    /**
     * The ICB, draw refs and constants rotate through three slots: the frame
     * being written must never touch the buffers a queued frame's cull
     * dispatch or executeCommands still reads on the GPU. A single set
     * crashed in the wild (command-buffer completion touching freed state)
     * once frames got long enough to overlap.
     */
    private static final int ICB_SLOTS = 3;
    private boolean icbEnabled;
    private long cullPipeline;
    private long icbOpaquePipeline;
    private long icbTranslucentPipeline;
    private final long[] icbSlots = new long[ICB_SLOTS];
    private final long[] icbIds = new long[ICB_SLOTS];
    private final long[] drawRefsBuffers = new long[ICB_SLOTS];
    private final long[] drawRefsContentsSlots = new long[ICB_SLOTS];
    private final long[] icbConstantsBuffers = new long[ICB_SLOTS];
    private final long[] icbConstantsContentsSlots = new long[ICB_SLOTS];
    private final long[] icbConstantsAddresses = new long[ICB_SLOTS];
    private int icbSlot;
    private long icb;
    private long icbId;
    private long drawRefsBuffer;
    private long drawRefsContents;
    private long icbConstantsBuffer;
    private long icbConstantsContents;
    private long icbConstantsAddress;
    private java.nio.ByteBuffer cullParams;
    private int icbOpaqueCount;
    private int icbTranslucentCount;
    private long[] icbResidencyBuffers = new long[0];
    private long[] icbResidencyTextures = new long[2];
    private final java.util.ArrayList<Long> residencyScratch = new java.util.ArrayList<>();
    private final org.joml.Vector4f planeScratch = new org.joml.Vector4f();
    private long depthWriteState;
    private long depthNoWriteState;
    private long atlasTexture;
    private int atlasWidth;
    private int atlasHeight;
    private int atlasGlIdRegistered;
    private boolean atlasMipsDirty;
    private long lastMipRegenFrame;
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
    /** Per-stage CPU milliseconds of the last presented frame (EMA-free). */
    private final java.util.LinkedHashMap<String, Double> stageMs =
            new java.util.LinkedHashMap<>();
    private long stageStart;

    private void lap(String stage) {
        long now = System.nanoTime();
        stageMs.put(stage, (now - stageStart) / 1_000_000.0);
        stageStart = now;
    }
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
        report.put("stageMs", new java.util.LinkedHashMap<>(stageMs));
        report.put("mirrorMs", MirrorTiming.reportAndReset());
        report.put("gpuFrameMs", Math.round(MetalBridge.lastGpuMs() * 100.0) / 100.0);
        report.put("gpuCulling", icbEnabled
                ? icbOpaqueCount + " opaque + " + icbTranslucentCount
                        + " translucent sections via ICB"
                : "off");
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
        for (int i = 0; i < ICB_SLOTS; i++) {
            for (long handle : new long[]{icbSlots[i], drawRefsBuffers[i],
                    icbConstantsBuffers[i]}) {
                if (handle != 0) {
                    MetalBridge.release(handle);
                }
            }
            icbSlots[i] = 0;
            drawRefsBuffers[i] = 0;
            icbConstantsBuffers[i] = 0;
        }
        for (long handle : new long[]{depthTexture, sodiumOpaquePipeline,
                sodiumTranslucentPipeline, vanillaOpaquePipeline,
                vanillaTranslucentPipeline, cullPipeline, icbOpaquePipeline,
                icbTranslucentPipeline,
                depthWriteState, depthNoWriteState,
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
        cullPipeline = 0;
        icbOpaquePipeline = 0;
        icbTranslucentPipeline = 0;
        icb = 0;
        drawRefsBuffer = 0;
        icbConstantsBuffer = 0;
        icbEnabled = false;
        if (cullParams != null) {
            MemoryUtil.memFree(cullParams);
            cullParams = null;
        }
        depthWriteState = 0;
        depthNoWriteState = 0;
        atlasTexture = 0;
        lightmapTexture = 0;
        if (atlasGlIdRegistered != 0) {
            TextureUpdateMirror.unregister(atlasGlIdRegistered);
            atlasGlIdRegistered = 0;
        }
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
        stageStart = System.nanoTime();
        ensureDepthTexture(Math.round(width * scale), Math.round(height * scale));
        lap("depth");
        refreshTextures();
        lap("textures");
        writeSkyVertices(width, height);
        lap("sky-cpu");

        long context = MetalBridge.beginFrame(metalLayer);
        lap("acquire");
        if (context == 0) {
            return "";
        }
        terrainBatchesLastFrame = 0;
        immediateDrawsLastFrame = 0;
        // GPU culling records before the render pass opens: blit reset +
        // compute encode into the ICB, all in this frame's command buffer.
        if (icbEnabled) {
            icbSlot = (icbSlot + 1) % ICB_SLOTS;
            icb = icbSlots[icbSlot];
            icbId = icbIds[icbSlot];
            drawRefsBuffer = drawRefsBuffers[icbSlot];
            drawRefsContents = drawRefsContentsSlots[icbSlot];
            icbConstantsBuffer = icbConstantsBuffers[icbSlot];
            icbConstantsContents = icbConstantsContentsSlots[icbSlot];
            icbConstantsAddress = icbConstantsAddresses[icbSlot];
        }
        boolean indirect = icbEnabled && prepareVanillaIndirect(context);
        lap("icb-prepare");
        MetalBridge.beginRenderPass(context, depthTexture);
        MetalBridge.encodeSkyPass(context, skyPipeline, depthWriteState,
                vertexBuffer, SkyGrid.VERTEX_COUNT);
        lap("sky-encode");
        // The Vulkan graph's order: opaque terrain, then world entities so
        // translucent water can veil them, then the rest (particles, GUI).
        if (indirect) {
            MetalBridge.executeIcb(context, icbOpaquePipeline, depthWriteState,
                    icb, 0, icbOpaqueCount, icbResidencyBuffers,
                    icbResidencyTextures);
        } else {
            encodeVanillaTerrain(context, false);
        }
        encodeSodiumTerrain(context, false);
        encodeImmediate(context, true);
        if (indirect) {
            MetalBridge.executeIcb(context, icbTranslucentPipeline,
                    depthNoWriteState, icb, icbOpaqueCount, icbTranslucentCount,
                    icbResidencyBuffers, icbResidencyTextures);
        } else {
            encodeVanillaTerrain(context, true);
        }
        encodeSodiumTerrain(context, true);
        encodeImmediate(context, false);
        lap("encode");
        MetalBridge.endFrame(context);
        lap("submit");
        return null;
    }

    /**
     * Record this frame's vanilla sections as bindless draw refs + constants,
     * then dispatch the cull that encodes the survivors into the ICB. Opaque
     * sections take ICB slots [0, opaqueCount), translucent the range after,
     * so each phase executes its own contiguous range.
     *
     * @return false when there is nothing to draw indirectly this frame
     */
    private boolean prepareVanillaIndirect(long context) {
        icbOpaqueCount = 0;
        icbTranslucentCount = 0;
        if (atlasTexture == 0 || lightmapTexture == 0
                || !TerrainMirror.isMetalMode()) {
            return false;
        }
        java.util.List<TerrainMirror.Pass> passes = TerrainMirror.passes();
        long quadIndices = SodiumTerrainMirror.metalQuadIndexBuffer();
        if (passes.isEmpty() || quadIndices == 0) {
            return false;
        }
        long atlasId = MetalBridge.textureGpuId(atlasTexture);
        long lightmapId = MetalBridge.textureGpuId(lightmapTexture);
        org.joml.Matrix4f base = new org.joml.Matrix4f();
        org.joml.Matrix4f model = new org.joml.Matrix4f();
        org.joml.Matrix4f planesFrom = null;
        residencyScratch.clear();

        int slot = 0;
        for (int phase = 0; phase < 2; phase++) {
            boolean translucent = phase == 1;
            for (TerrainMirror.Pass pass : passes) {
                if (pass.translucent() != translucent) {
                    continue;
                }
                base.set(METAL_CLIP_FIX).mul(pass.projection()).mul(pass.view());
                if (planesFrom == null) {
                    planesFrom = new org.joml.Matrix4f(base);
                }
                for (TerrainMirror.SectionDraw section : pass.sections()) {
                    long[] mesh = TerrainMirror.metalMesh(section.key());
                    if (mesh == null || slot >= ICB_CAPACITY) {
                        continue;
                    }
                    long constantsAt = icbConstantsContents
                            + (long) slot * ICB_CONSTANT_BYTES;
                    base.translate(section.offsetX(), section.offsetY(),
                            section.offsetZ(), model);
                    writeMatrix(model, constantsAt);
                    MemoryUtil.memPutFloat(constantsAt + 64, section.offsetX());
                    MemoryUtil.memPutFloat(constantsAt + 68, section.offsetY());
                    MemoryUtil.memPutFloat(constantsAt + 72, section.offsetZ());
                    MemoryUtil.memPutFloat(constantsAt + 76, 0f);
                    MemoryUtil.memPutFloat(constantsAt + 80, pass.fogColor()[0]);
                    MemoryUtil.memPutFloat(constantsAt + 84, pass.fogColor()[1]);
                    MemoryUtil.memPutFloat(constantsAt + 88, pass.fogColor()[2]);
                    MemoryUtil.memPutFloat(constantsAt + 92, pass.fogColor()[3]);
                    MemoryUtil.memPutFloat(constantsAt + 96, pass.fogStart());
                    MemoryUtil.memPutFloat(constantsAt + 100, pass.fogEnd());
                    MemoryUtil.memPutFloat(constantsAt + 104, pass.fogShape());
                    MemoryUtil.memPutFloat(constantsAt + 108, 0f);
                    MemoryUtil.memPutLong(constantsAt + 112, atlasId);
                    MemoryUtil.memPutLong(constantsAt + 120, lightmapId);

                    long refAt = drawRefsContents + (long) slot * DRAW_REF_BYTES;
                    MemoryUtil.memPutLong(refAt, mesh[3]);
                    MemoryUtil.memPutLong(refAt + 8, icbConstantsAddress
                            + (long) slot * ICB_CONSTANT_BYTES);
                    MemoryUtil.memPutFloat(refAt + 16, section.offsetX());
                    MemoryUtil.memPutFloat(refAt + 20, section.offsetY());
                    MemoryUtil.memPutFloat(refAt + 24, section.offsetZ());
                    MemoryUtil.memPutFloat(refAt + 28, 0f);
                    MemoryUtil.memPutFloat(refAt + 32, section.offsetX() + 16f);
                    MemoryUtil.memPutFloat(refAt + 36, section.offsetY() + 16f);
                    MemoryUtil.memPutFloat(refAt + 40, section.offsetZ() + 16f);
                    MemoryUtil.memPutFloat(refAt + 44, 0f);
                    MemoryUtil.memPutInt(refAt + 48, (int) mesh[2]);
                    MemoryUtil.memPutInt(refAt + 52, 0);
                    MemoryUtil.memPutInt(refAt + 56, 0);
                    MemoryUtil.memPutInt(refAt + 60, 0);

                    residencyScratch.add(mesh[0]);
                    slot++;
                    if (translucent) {
                        icbTranslucentCount++;
                    } else {
                        icbOpaqueCount++;
                    }
                }
            }
        }
        if (slot == 0 || planesFrom == null) {
            return false;
        }

        // Every draw sees the same camera; one plane set culls the frame.
        for (int i = 0; i < 6; i++) {
            planesFrom.frustumPlane(i, planeScratch);
            cullParams.putFloat(i * 16, planeScratch.x)
                    .putFloat(i * 16 + 4, planeScratch.y)
                    .putFloat(i * 16 + 8, planeScratch.z)
                    .putFloat(i * 16 + 12, planeScratch.w);
        }
        cullParams.putLong(96, MetalBridge.bufferGpuAddress(quadIndices));
        cullParams.putLong(104, icbId);
        cullParams.putInt(112, slot);
        cullParams.putInt(116, 0);

        residencyScratch.add(icbConstantsBuffer);
        residencyScratch.add(quadIndices);
        if (icbResidencyBuffers.length != residencyScratch.size()) {
            icbResidencyBuffers = new long[residencyScratch.size()];
        }
        for (int i = 0; i < icbResidencyBuffers.length; i++) {
            icbResidencyBuffers[i] = residencyScratch.get(i);
        }
        icbResidencyTextures[0] = atlasTexture;
        icbResidencyTextures[1] = lightmapTexture;

        MetalBridge.dispatchCull(context, cullPipeline, icb, drawRefsBuffer,
                MemoryUtil.memAddress(cullParams), 120, slot);
        terrainBatchesLastFrame += slot;
        return true;
    }

    private static void writeMatrix(org.joml.Matrix4f matrix, long address) {
        MemoryUtil.memPutFloat(address, matrix.m00());
        MemoryUtil.memPutFloat(address + 4, matrix.m01());
        MemoryUtil.memPutFloat(address + 8, matrix.m02());
        MemoryUtil.memPutFloat(address + 12, matrix.m03());
        MemoryUtil.memPutFloat(address + 16, matrix.m10());
        MemoryUtil.memPutFloat(address + 20, matrix.m11());
        MemoryUtil.memPutFloat(address + 24, matrix.m12());
        MemoryUtil.memPutFloat(address + 28, matrix.m13());
        MemoryUtil.memPutFloat(address + 32, matrix.m20());
        MemoryUtil.memPutFloat(address + 36, matrix.m21());
        MemoryUtil.memPutFloat(address + 40, matrix.m22());
        MemoryUtil.memPutFloat(address + 44, matrix.m23());
        MemoryUtil.memPutFloat(address + 48, matrix.m30());
        MemoryUtil.memPutFloat(address + 52, matrix.m31());
        MemoryUtil.memPutFloat(address + 56, matrix.m32());
        MemoryUtil.memPutFloat(address + 60, matrix.m33());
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
        // The atlas is read back ONCE; every animation frame afterwards
        // arrives through the texSubImage seam as a region copy. A full
        // 8192x8192 modpack atlas is 256 MB per readback -- the load test
        // measured that alone collapsing the frame rate (§7 lesson 23).
        if (atlasGlId != 0 && (atlasTexture == 0
                || TextureUpdateMirror.pollDirty(atlasGlId))) {
            if (atlasTexture == 0) {
                int[] size = new int[2];
                java.nio.ByteBuffer pixels = readGlTexture(atlasGlId, size,
                        atlasScratch, atlasWidth, atlasHeight);
                if (pixels != null) {
                    atlasScratch = pixels;
                    atlasTexture = MetalBridge.createRgbaTextureMipmapped(
                            size[0], size[1]);
                    atlasWidth = size[0];
                    atlasHeight = size[1];
                    MetalBridge.textureUpload(atlasTexture, size[0], size[1],
                            MemoryUtil.memAddress(pixels));
                    TextureUpdateMirror.register(atlasGlId, atlasTexture,
                            size[0], size[1]);
                    atlasGlIdRegistered = atlasGlId;
                    MetalBridge.generateMipmaps(atlasTexture);
                    lastMipRegenFrame = frames;
                }
            } else {
                atlasMipsDirty = true;
            }
        }
        // Mips lag level 0 by up to 20 frames; the visible cost of a stale
        // mip on an animated sprite is far below a per-frame 8K regen.
        if (atlasMipsDirty && frames - lastMipRegenFrame >= 20) {
            MetalBridge.generateMipmaps(atlasTexture);
            lastMipRegenFrame = frames;
            atlasMipsDirty = false;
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
        cullPipeline = MetalBridge.createCullPipeline();
        icbOpaquePipeline = MetalBridge.createIcbTerrainPipeline(false);
        icbTranslucentPipeline = MetalBridge.createIcbTerrainPipeline(true);
        icbEnabled = cullPipeline != 0 && icbOpaquePipeline != 0
                && icbTranslucentPipeline != 0;
        for (int i = 0; icbEnabled && i < ICB_SLOTS; i++) {
            icbSlots[i] = MetalBridge.createIcb(ICB_CAPACITY);
            drawRefsBuffers[i] = MetalBridge.createSharedBuffer(
                    (long) ICB_CAPACITY * DRAW_REF_BYTES);
            icbConstantsBuffers[i] = MetalBridge.createSharedBuffer(
                    (long) ICB_CAPACITY * ICB_CONSTANT_BYTES);
            if (icbSlots[i] == 0 || drawRefsBuffers[i] == 0
                    || icbConstantsBuffers[i] == 0) {
                icbEnabled = false;
                break;
            }
            icbIds[i] = MetalBridge.icbGpuId(icbSlots[i]);
            drawRefsContentsSlots[i] = MetalBridge.bufferContents(drawRefsBuffers[i]);
            icbConstantsContentsSlots[i] =
                    MetalBridge.bufferContents(icbConstantsBuffers[i]);
            icbConstantsAddresses[i] =
                    MetalBridge.bufferGpuAddress(icbConstantsBuffers[i]);
        }
        if (icbEnabled) {
            cullParams = MemoryUtil.memAlloc(120);
        } else {
            LOGGER.warn("GPU culling unavailable; vanilla terrain stays on the "
                    + "per-draw path.");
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
