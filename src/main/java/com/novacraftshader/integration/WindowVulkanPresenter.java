package com.novacraftshader.integration;

import com.novacraftshader.core.CommandPool;
import com.novacraftshader.core.DeviceMemory;
import com.novacraftshader.core.GpuBuffer;
import com.novacraftshader.core.GpuImage;
import com.novacraftshader.core.GraphicsPipeline;
import com.novacraftshader.core.LogicalDevice;
import com.novacraftshader.core.RenderTarget;
import com.novacraftshader.core.Swapchain;
import com.novacraftshader.core.TerrainPipeline;
import com.novacraftshader.core.VulkanContext;
import com.novacraftshader.core.VulkanResult;
import com.novacraftshader.graphics.SceneRenderer;
import com.novacraftshader.graphics.SkyGrid;
import com.novacraftshader.platform.MacObjC;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWNativeCocoa;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.EXTMetalSurface;
import org.lwjgl.vulkan.KHRSurface;
import org.lwjgl.vulkan.KHRSwapchain;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkImageBlit;
import org.lwjgl.vulkan.VkMetalSurfaceCreateInfoEXT;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Owns everything visible in the game window when Vulkan-window mode is on.
 *
 * <p>The window was created {@code GLFW_NO_API} (see {@link VulkanWindowMode}),
 * so nothing else can draw to it: a full-window {@code CAMetalLayer} presented
 * through MoltenVK is the window's entire content. This class is called once
 * per game frame from the {@code flipFrame} seam and draws the current state
 * of the migration -- plan Phase 4 step 1: the sky. {@link SkyGrid} evaluates
 * the live camera's view rays against the level's sky colour, so time of day,
 * biome and where the player looks all show; before a level exists the same
 * path degenerates to the loading near-black.
 *
 * <p>The presentation discipline is the one the overlay bridge established and
 * measured ({@code MetalLayerBridge}): never wait on the game thread --
 * acquisition with zero timeout, fences polled on later frames, in-flight
 * capped below the drawable pool, {@code displaySyncEnabled} off. Resize is
 * polled per frame rather than event-driven: when the window size stops
 * matching, the swapchain, render target and pipeline are rebuilt, which folds
 * resize, fullscreen and display moves into one code path.
 */
public final class WindowVulkanPresenter {

    private static final Logger LOGGER = LoggerFactory.getLogger(WindowVulkanPresenter.class);

    /** Consecutive frame failures tolerated before the presenter gives up. */
    private static final int FAILURE_LIMIT = 10;

    /** {@code frameOnce} outcome: nothing to present this frame. Not a fault. */
    private static final String SKIPPED = "__skipped__";

    private final VulkanContext context;

    private boolean initialized;
    private boolean broken;
    private long metalLayer;
    private long surface = VK10.VK_NULL_HANDLE;
    private Swapchain swapchain;
    private DeviceMemory allocator;
    private CommandPool commands;
    private RenderTarget target;
    private GraphicsPipeline pipeline;
    private TerrainPipeline terrainPipeline;
    private TerrainPipeline translucentPipeline;
    private com.novacraftshader.core.SodiumChunkPipeline sodiumPipeline;
    private com.novacraftshader.core.SodiumChunkPipeline sodiumTranslucentPipeline;
    private boolean sodiumAtlasBound;
    private long sodiumDrawsLastFrame;
    private final java.util.EnumMap<com.novacraftshader.core.EntityPipeline.Kind,
            com.novacraftshader.core.EntityPipeline> immediatePipelines =
            new java.util.EnumMap<>(com.novacraftshader.core.EntityPipeline.Kind.class);
    private ByteBuffer entityPushScratch;
    private ByteBuffer sodiumPushScratch;
    private long entityDrawsLastFrame;
    private boolean atlasBound;
    private GpuBuffer[] vertexSlots;
    private ByteBuffer vertexScratch;
    private ByteBuffer pushScratch;
    private final float[] gridFloats = new float[SkyGrid.FLOAT_COUNT];
    private int layerWidth;
    private int layerHeight;
    private float layerScale = 1f;

    /**
     * Vsync by pacing, not by FIFO: a FIFO present blocks the game thread
     * when the queue fills (measured 47 fps, 1%% low 2.7), so the swapchain
     * stays IMMEDIATE and vsync simply skips presents until the next refresh
     * interval. The screen cannot show more frames either way.
     */
    private long lastPresentNanos;
    private long refreshIntervalNanos;

    /**
     * GL clip space to Vulkan clip space: y flips, z compresses from -1..1 to
     * 0..1. Applied on the left of the game's own projection so the captured
     * matrices can be used untouched.
     */
    private static final org.joml.Matrix4f CLIP_FIX = new org.joml.Matrix4f(
            1f, 0f, 0f, 0f,
            0f, -1f, 0f, 0f,
            0f, 0f, 0.5f, 0f,
            0f, 0f, 0.5f, 1f);

    private long terrainDrawsLastFrame;
    private volatile java.util.List<com.novacraftshader.graph.RenderGraph.PassTiming>
            lastPassTimings;
    private volatile java.util.Map<String, String> lastResourceLifetimes;

    private final ArrayDeque<CommandPool.Submission> inFlight = new ArrayDeque<>();
    private final ArrayDeque<int[]> inFlightQuerySlots = new ArrayDeque<>();

    // GPU per-pass timing via timestamp queries. Slots rotate with frames in
    // flight; results are read when the owning submission's fence completes.
    private static final int QUERY_SLOTS = 3;
    private static final int QUERIES_PER_SLOT = 9; // frame start + up to 8 passes
    private long queryPool = VK10.VK_NULL_HANDLE;
    private double timestampPeriodNs;
    private int querySlotCursor;
    private volatile java.util.Map<String, Double> lastGpuPassMs;
    private java.util.List<String> lastPassNames;
    private int consecutiveFailures;
    private volatile String lastError;
    private long presented;
    private long skipped;

    public WindowVulkanPresenter(VulkanContext context) {
        this.context = context;
    }

    /** One game frame. Render thread only, via {@link VulkanWindowMode#flip}. */
    public void frame() {
        if (broken) {
            return;
        }

        String failure;
        try {
            failure = frameOnce();
        } catch (Throwable t) {
            LOGGER.error("The window presenter threw", t);
            failure = t.toString();
        }

        if (failure == SKIPPED) {
            skipped++;
            return;
        }
        if (failure == null) {
            presented++;
            consecutiveFailures = 0;
            return;
        }

        lastError = failure;
        consecutiveFailures++;
        if (consecutiveFailures >= FAILURE_LIMIT) {
            broken = true;
            LOGGER.error("Window presenter: {} consecutive failures, last: {}. "
                    + "The window will stop updating; the game itself keeps running "
                    + "on the shadow GL context.", FAILURE_LIMIT, failure);
            VulkanWindowMode.recordFailure(failure);
        }
    }

    /** What the presenter has done so far, for the TestController. */
    public Map<String, Object> report() {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("initialized", initialized);
        report.put("broken", broken);
        report.put("presentedFrames", presented);
        report.put("skippedFrames", skipped);
        report.put("surfaceSize", swapchain == null ? null
                : swapchain.width() + "x" + swapchain.height());
        report.put("terrainDrawsLastFrame", terrainDrawsLastFrame);
        report.put("sodiumDrawsLastFrame", sodiumDrawsLastFrame);
        report.put("sodiumTerrain", SodiumTerrainMirror.report());
        java.util.List<com.novacraftshader.graph.RenderGraph.PassTiming> timings =
                lastPassTimings;
        if (timings != null) {
            Map<String, Object> passes = new LinkedHashMap<>();
            for (com.novacraftshader.graph.RenderGraph.PassTiming timing : timings) {
                passes.put(timing.name(),
                        Math.round(timing.cpuMillis() * 1000.0) / 1000.0);
            }
            report.put("passRecordMs", passes);
        }
        java.util.Map<String, String> lifetimes = lastResourceLifetimes;
        if (lifetimes != null) {
            report.put("graphResources", lifetimes);
        }
        java.util.Map<String, Double> gpu = lastGpuPassMs;
        report.put("gpuMs", queryPool == VK10.VK_NULL_HANDLE
                ? "unsupported" : (gpu == null ? null : gpu));
        report.put("entityDrawsLastFrame", entityDrawsLastFrame);
        report.put("terrain", TerrainMirror.report());
        report.put("immediate", ImmediateMirror.report());
        report.put("lastError", lastError);
        return report;
    }

    /** Release everything. Render thread only. */
    public void close() {
        LogicalDevice device = context == null ? null : context.computeDevice();
        if (device != null && device.isUsable()) {
            VK10.vkDeviceWaitIdle(device.device());
        }
        while (!inFlight.isEmpty()) {
            inFlight.pollFirst().close();
        }
        inFlightQuerySlots.clear();
        closeRenderResources();
        if (pushScratch != null) {
            MemoryUtil.memFree(pushScratch);
            pushScratch = null;
        }
        if (entityPushScratch != null) {
            MemoryUtil.memFree(entityPushScratch);
            entityPushScratch = null;
        }
        if (sodiumPushScratch != null) {
            MemoryUtil.memFree(sodiumPushScratch);
            sodiumPushScratch = null;
        }
        if (queryPool != VK10.VK_NULL_HANDLE) {
            VK10.vkDestroyQueryPool(context.computeDevice().device(), queryPool, null);
            queryPool = VK10.VK_NULL_HANDLE;
        }
        if (commands != null) {
            commands.close();
            commands = null;
        }
        if (swapchain != null) {
            swapchain.close();
            swapchain = null;
        }
        if (allocator != null) {
            allocator.close();
            allocator = null;
        }
        if (surface != VK10.VK_NULL_HANDLE && context != null) {
            KHRSurface.vkDestroySurfaceKHR(context.instance().instance(), surface, null);
            surface = VK10.VK_NULL_HANDLE;
        }
        if (metalLayer != 0) {
            MacObjC.send(metalLayer, MacObjC.sel("removeFromSuperlayer"));
            MacObjC.send(metalLayer, MacObjC.sel("release"));
            metalLayer = 0;
        }
        initialized = false;
    }

    private void closeRenderResources() {
        if (vertexSlots != null) {
            for (GpuBuffer slot : vertexSlots) {
                if (slot != null) {
                    slot.close();
                }
            }
            vertexSlots = null;
        }
        if (vertexScratch != null) {
            MemoryUtil.memFree(vertexScratch);
            vertexScratch = null;
        }
        ImmediateMirror.setPipeline(null);
        if (sodiumTranslucentPipeline != null) {
            sodiumTranslucentPipeline.close();
            sodiumTranslucentPipeline = null;
        }
        if (sodiumPipeline != null) {
            sodiumPipeline.close();
            sodiumPipeline = null;
        }
        for (com.novacraftshader.core.EntityPipeline pipeline : immediatePipelines.values()) {
            pipeline.close();
        }
        immediatePipelines.clear();
        if (translucentPipeline != null) {
            translucentPipeline.close();
            translucentPipeline = null;
        }
        if (terrainPipeline != null) {
            terrainPipeline.close();
            terrainPipeline = null;
        }
        if (pipeline != null) {
            pipeline.close();
            pipeline = null;
        }
        if (target != null) {
            target.close();
            target = null;
        }
    }

    // ---- per-frame ----

    private String frameOnce() {
        long window = VulkanWindowMode.visibleWindow();
        if (window == 0) {
            return SKIPPED;
        }

        int width;
        int height;
        float scale;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer pWidth = stack.mallocInt(1);
            IntBuffer pHeight = stack.mallocInt(1);
            GLFW.glfwGetWindowSize(window, pWidth, pHeight);
            width = pWidth.get(0);
            height = pHeight.get(0);
            // Retina: the layer is sized in points but drawn in pixels. A
            // NO_API window reports no framebuffer of its own, so the content
            // scale is the source of truth.
            java.nio.FloatBuffer pScaleX = stack.mallocFloat(1);
            java.nio.FloatBuffer pScaleY = stack.mallocFloat(1);
            GLFW.glfwGetWindowContentScale(window, pScaleX, pScaleY);
            scale = Math.max(1f, pScaleX.get(0));
        }
        if (width <= 0 || height <= 0) {
            // Minimized. A normal pause, same as an unavailable drawable.
            return SKIPPED;
        }

        if (!initialized) {
            String failure = initialize(window, width, height, scale);
            if (failure != null) {
                return failure;
            }
        } else if (width != layerWidth || height != layerHeight
                || scale != layerScale) {
            String failure = resize(width, height, scale);
            if (failure != null) {
                return failure;
            }
        }

        // Reclaim finished submissions; never wait for one.
        while (!inFlight.isEmpty() && inFlight.peekFirst().isComplete()) {
            inFlight.pollFirst().close();
            int[] slot = inFlightQuerySlots.pollFirst();
            if (slot != null && slot[0] >= 0) {
                readGpuTimings(slot[0], slot[1]);
            }
        }
        if (inFlight.size() >= Math.max(1, swapchain.imageCount() - 1)) {
            return SKIPPED;
        }

        if (VulkanWindowMode.isVsyncRequested()) {
            if (refreshIntervalNanos == 0) {
                org.lwjgl.glfw.GLFWVidMode mode = GLFW.glfwGetVideoMode(
                        GLFW.glfwGetPrimaryMonitor());
                int refresh = mode == null ? 60 : Math.max(30, mode.refreshRate());
                refreshIntervalNanos = 1_000_000_000L / refresh;
            }
            long now = System.nanoTime();
            if (now - lastPresentNanos < refreshIntervalNanos) {
                return SKIPPED;
            }
            lastPresentNanos = now;
        }

        int imageIndex = swapchain.acquire(0);
        if (imageIndex == Swapchain.ACQUIRE_NOT_READY) {
            return SKIPPED;
        }
        if (imageIndex < 0) {
            if (swapchain.recreate(Math.round(layerWidth * layerScale),
                    Math.round(layerHeight * layerScale))) {
                return "swapchain was out of date; recreated";
            }
            return "image acquisition failed and recreation did not help";
        }

        String vertexFailure = writeSkyVertices(imageIndex, width, height);
        if (vertexFailure != null) {
            return vertexFailure;
        }
        GpuBuffer skyVertices = vertexSlots[imageIndex];

        // The frame as a declared pass list with its resources; the graph
        // derives the colour hazard barrier from the declarations (B1)
        // instead of a pass hand-placing it.
        com.novacraftshader.graph.RenderGraph graph =
                new com.novacraftshader.graph.RenderGraph();
        com.novacraftshader.graph.RenderGraph.ResourceHandle colorRes =
                graph.resource("frame-color");
        com.novacraftshader.graph.RenderGraph.ResourceHandle depthRes =
                graph.transientResource("frame-depth");
        com.novacraftshader.graph.RenderGraph.ResourceHandle swapchainRes =
                graph.resource("swapchain-image");
        com.novacraftshader.graph.RenderGraph.ResourceHandle[] colorDepth =
                {colorRes, depthRes};
        com.novacraftshader.graph.RenderGraph.ResourceHandle[] none = {};
        graph.barriers((resource, fromPass, toPass, commandBuffer) -> {
                    // Only the frame colour crosses a hazard today: written as
                    // an attachment through frame-end, read by the blit.
                    if (resource == colorRes) {
                        target.color().transition(commandBuffer,
                                VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                                VK10.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT,
                                VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                                VK10.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT,
                                VK10.VK_ACCESS_TRANSFER_READ_BIT);
                    }
                })
                .pass("frame-begin", none, colorDepth, commandBuffer -> {
                    // WAR fences against the previous frame; see
                    // MetalLayerBridge for why the colour transition is
                    // recorded here with real stages.
                    target.color().transition(commandBuffer,
                            VK10.VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,
                            VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                            VK10.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT,
                            VK10.VK_ACCESS_TRANSFER_READ_BIT,
                            VK10.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT);
                    VK10.vkCmdPipelineBarrier(commandBuffer,
                            VK10.VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT
                                    | VK10.VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT,
                            VK10.VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT
                                    | VK10.VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT,
                            0, null, null, null);
                    target.begin(commandBuffer);
                })
                .pass("sky", none, colorDepth, commandBuffer ->
                        pipeline.draw(commandBuffer, skyVertices, SkyGrid.VERTEX_COUNT))
                .pass("terrain-opaque", none, colorDepth,
                        cmd -> recordTerrain(cmd, false))
                .pass("sodium-opaque", none, colorDepth,
                        cmd -> recordSodiumTerrain(cmd, false))
                .pass("entities", none, colorDepth,
                        cmd -> recordImmediate(cmd, true))
                .pass("terrain-translucent", none, colorDepth,
                        cmd -> recordTerrain(cmd, true))
                .pass("sodium-translucent", none, colorDepth,
                        cmd -> recordSodiumTerrain(cmd, true))
                .pass("immediate-rest", none, colorDepth,
                        cmd -> recordImmediate(cmd, false))
                // Ends the render pass; the colour transition to TRANSFER_SRC
                // is no longer here -- the graph derives it from frame-end's
                // write and present-blit's read.
                .pass("frame-end", none, new com.novacraftshader.graph
                                .RenderGraph.ResourceHandle[]{colorRes},
                        commandBuffer -> target.end(commandBuffer))
                .pass("present-blit",
                        new com.novacraftshader.graph.RenderGraph
                                .ResourceHandle[]{colorRes},
                        new com.novacraftshader.graph.RenderGraph
                                .ResourceHandle[]{swapchainRes},
                        commandBuffer -> {
                    MetalLayerBridge.transition(commandBuffer, swapchain.image(imageIndex),
                            VK10.VK_IMAGE_LAYOUT_UNDEFINED,
                            VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                            VK10.VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
                            VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                            0, VK10.VK_ACCESS_TRANSFER_WRITE_BIT);
                    blitToSwapchain(commandBuffer, imageIndex);
                    MetalLayerBridge.transition(commandBuffer, swapchain.image(imageIndex),
                            VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                            KHRSwapchain.VK_IMAGE_LAYOUT_PRESENT_SRC_KHR,
                            VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                            VK10.VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,
                            VK10.VK_ACCESS_TRANSFER_WRITE_BIT, 0);
                });

        int querySlot = queryPool == VK10.VK_NULL_HANDLE
                ? -1 : (querySlotCursor++ % QUERY_SLOTS);
        lastPassNames = graph.passNames();
        CommandPool.Submission submission = commands.submitAsync(commandBuffer -> {
            // Whole-frame GPU time only: both timestamps sit outside the
            // render pass. MoltenVK segfaulted on timestamps inside one, and
            // on a tile-based GPU the passes execute interleaved anyway, so a
            // per-pass split inside a single encoder would be fiction.
            if (querySlot >= 0) {
                int base = querySlot * QUERIES_PER_SLOT;
                VK10.vkCmdResetQueryPool(commandBuffer, queryPool, base, 2);
                VK10.vkCmdWriteTimestamp(commandBuffer,
                        VK10.VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, queryPool, base);
            }
            lastPassTimings = graph.record(commandBuffer);
            lastResourceLifetimes = graph.resourceLifetimes();
            if (querySlot >= 0) {
                VK10.vkCmdWriteTimestamp(commandBuffer,
                        VK10.VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,
                        queryPool, querySlot * QUERIES_PER_SLOT + 1);
            }
        }, swapchain.imageAvailableSemaphore(),
                swapchain.renderFinishedSemaphore(imageIndex));

        if (submission == null) {
            return "the sky pass could not be submitted; see the log";
        }
        inFlight.addLast(submission);
        inFlightQuerySlots.addLast(new int[]{querySlot,
                lastPassNames == null ? 0 : lastPassNames.size()});

        if (!swapchain.present(imageIndex)) {
            return "presentation reported the swapchain out of date";
        }
        return null;
    }

    // ---- the terrain ----

    /**
     * Plan Phase 4 step 2: the solid terrain pass, drawn from the mirrored
     * meshes with the matrices and visible-section list the game computed for
     * this very frame. Runs inside the same render pass as the sky, after it,
     * with the depth test sorting them out.
     */
    private void recordTerrain(org.lwjgl.vulkan.VkCommandBuffer commandBuffer,
                               boolean translucentPhase) {
        if (!translucentPhase) {
            terrainDrawsLastFrame = 0;
        }
        if (terrainPipeline == null || !TerrainMirror.isInstalled()) {
            return;
        }
        java.util.List<TerrainMirror.Pass> passes = TerrainMirror.passes();
        GpuBuffer quadIndices = TerrainMirror.quadIndexBuffer();
        if (passes.isEmpty() || quadIndices == null) {
            return;
        }
        GpuImage atlas = TerrainMirror.atlas();
        GpuImage lightmap = TerrainMirror.lightmap();
        if (atlas == null || lightmap == null) {
            return;
        }
        if (!atlasBound) {
            terrainPipeline.bindAtlas(atlas, lightmap);
            translucentPipeline.bindAtlas(atlas, lightmap);
            atlasBound = true;
        }

        org.joml.Matrix4f base = new org.joml.Matrix4f();
        org.joml.Matrix4f model = new org.joml.Matrix4f();

        for (TerrainMirror.Pass pass : passes) {
            if (pass.translucent() != translucentPhase) {
                continue;
            }
            TerrainPipeline active = pass.translucent()
                    ? translucentPipeline : terrainPipeline;
            active.bind(commandBuffer);
            // clipFix * projection * view; each section adds its translation.
            base.set(CLIP_FIX).mul(pass.projection()).mul(pass.view());
            for (TerrainMirror.SectionDraw section : pass.sections()) {
                TerrainMirror.Mesh mesh = TerrainMirror.mesh(section.key());
                if (mesh == null) {
                    continue;
                }
                base.translate(section.offsetX(), section.offsetY(), section.offsetZ(),
                        model);
                model.get(0, pushScratch);
                pushScratch.putFloat(64, section.offsetX())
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
                active.draw(commandBuffer, mesh.vertices(), quadIndices,
                        mesh.indexCount(), pushScratch);
                terrainDrawsLastFrame++;
            }
        }
    }

    /**
     * Plan Phase 4 step 4: entities and block entities, replayed from the
     * immediate-mode mirror in the order the game drew them, after terrain in
     * the same pass so depth sorts everything together.
     */
    private void recordImmediate(org.lwjgl.vulkan.VkCommandBuffer commandBuffer,
                                 boolean worldPhase) {
        if (worldPhase) {
            entityDrawsLastFrame = 0;
        }
        if (immediatePipelines.isEmpty() || !ImmediateMirror.isInstalled()) {
            return;
        }
        java.util.List<ImmediateMirror.Draw> draws = ImmediateMirror.draws();
        GpuBuffer arena = ImmediateMirror.arena();
        GpuBuffer quadIndices = TerrainMirror.quadIndexBuffer();
        GpuImage lightmap = TerrainMirror.lightmap();
        if (draws.isEmpty() || arena == null || quadIndices == null || lightmap == null) {
            return;
        }
        // Registration writes all bindings, so the lightmap and overlay must
        // be known to the pipeline that owns the descriptor sets before any
        // set is made. Frames with no entity draw fall back to the lightmap
        // as the overlay placeholder: only the entity shaders sample it.
        com.novacraftshader.core.EntityPipeline setOwner =
                immediatePipelines.get(com.novacraftshader.core.EntityPipeline.Kind.ENTITY);
        setOwner.setLightmap(lightmap);
        int overlayGlId = 0;
        for (ImmediateMirror.Draw draw : draws) {
            if (draw.overlayGlId() != 0) {
                overlayGlId = draw.overlayGlId();
                break;
            }
        }
        com.novacraftshader.core.GpuImage overlay =
                ImmediateMirror.overlayImage(overlayGlId);
        setOwner.setOverlay(overlay != null ? overlay : lightmap);

        org.joml.Matrix4f mvp = new org.joml.Matrix4f();
        com.novacraftshader.core.EntityPipeline bound = null;
        for (ImmediateMirror.Draw draw : draws) {
            // World-phase entities draw before translucent water so it can
            // veil them; everything else (particles, GUI, text) draws after.
            boolean isWorldEntity =
                    draw.kind() == com.novacraftshader.core.EntityPipeline.Kind.ENTITY
                    || draw.kind() == com.novacraftshader.core.EntityPipeline
                            .Kind.ENTITY_TRANSLUCENT
                    || draw.kind() == com.novacraftshader.core.EntityPipeline
                            .Kind.TEXT_WORLD;
            if (isWorldEntity != worldPhase) {
                continue;
            }
            boolean needsTexture =
                    draw.kind() != com.novacraftshader.core.EntityPipeline.Kind.GUI_COLOR;
            long textureSet = needsTexture
                    ? ImmediateMirror.textureSet(draw.textureGlId())
                    : ImmediateMirror.anyTextureSet();
            if (textureSet == VK10.VK_NULL_HANDLE) {
                continue;
            }
            com.novacraftshader.core.EntityPipeline wanted =
                    immediatePipelines.get(draw.kind());
            if (wanted != bound) {
                wanted.bind(commandBuffer);
                bound = wanted;
            }
            mvp.set(CLIP_FIX).mul(draw.projection()).mul(draw.modelView());
            mvp.get(0, entityPushScratch);
            entityPushScratch.putFloat(64, draw.red()).putFloat(68, draw.green())
                    .putFloat(72, draw.blue()).putFloat(76, draw.alpha());
            bound.draw(commandBuffer, arena, draw.arenaOffset(), textureSet,
                    quadIndices, draw.indexCount(), entityPushScratch);
            entityDrawsLastFrame++;
        }
    }

    /**
     * Sodium's terrain, replayed from the mirrored region arenas as multi-draw
     * batches. Empty unless Sodium is installed and its mixins applied.
     */
    private void recordSodiumTerrain(org.lwjgl.vulkan.VkCommandBuffer commandBuffer,
                                     boolean translucentPhase) {
        if (!translucentPhase) {
            sodiumDrawsLastFrame = 0;
        }
        if (sodiumPipeline == null || !SodiumTerrainMirror.isInstalled()) {
            return;
        }
        java.util.List<SodiumTerrainMirror.RegionBatch> batches =
                SodiumTerrainMirror.batches();
        GpuBuffer quadIndices = TerrainMirror.quadIndexBuffer();
        if (batches.isEmpty() || quadIndices == null) {
            return;
        }
        GpuImage atlas = TerrainMirror.atlas();
        GpuImage lightmap = TerrainMirror.lightmap();
        if (atlas == null || lightmap == null) {
            return;
        }
        if (!sodiumAtlasBound) {
            sodiumPipeline.bindAtlas(atlas, lightmap);
            sodiumTranslucentPipeline.bindAtlas(atlas, lightmap);
            sodiumAtlasBound = true;
        }

        org.joml.Matrix4f mvp = new org.joml.Matrix4f();
        com.novacraftshader.core.SodiumChunkPipeline bound = null;
        for (SodiumTerrainMirror.RegionBatch batch : batches) {
            if (batch.translucent() != translucentPhase) {
                continue;
            }
            GpuBuffer arena = SodiumTerrainMirror.arena(batch.bufferHandle());
            if (arena == null) {
                continue;
            }
            // Translucent batches index through the region's own mirrored
            // index arena (Sodium's sorted u32 indices); opaque ones use the
            // shared quad buffer.
            GpuBuffer indices = batch.translucent()
                    ? SodiumTerrainMirror.arena(batch.indexBufferHandle())
                    : quadIndices;
            if (indices == null) {
                continue;
            }
            com.novacraftshader.core.SodiumChunkPipeline wanted = batch.translucent()
                    ? sodiumTranslucentPipeline : sodiumPipeline;
            if (wanted != bound) {
                wanted.bind(commandBuffer);
                bound = wanted;
            }
            mvp.set(CLIP_FIX).mul(batch.projection()).mul(batch.modelView());
            mvp.get(0, sodiumPushScratch);
            sodiumPushScratch.putFloat(64, batch.offsetX())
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
            wanted.drawBatch(commandBuffer, arena, indices,
                    batch.indexCounts(), batch.firstIndices(), batch.baseVertices(),
                    sodiumPushScratch);
            sodiumDrawsLastFrame += batch.indexCounts().length;
        }
    }

    // ---- the sky ----

    private String writeSkyVertices(int imageIndex, int width, int height) {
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
            // Approximations until the real fog colour is plumbed through:
            // vanilla's horizon fog sits between the sky colour and white, and
            // the void below fades toward darkness.
            horizon = new float[]{
                    sky[0] * 0.75f + 0.25f * brightness(sky),
                    sky[1] * 0.75f + 0.25f * brightness(sky),
                    sky[2] * 0.75f + 0.25f * brightness(sky)};
            below = new float[]{sky[0] * 0.2f, sky[1] * 0.2f, sky[2] * 0.2f};
        }

        SkyGrid.build(gridFloats, rotation, fov, width / (float) height,
                sky, horizon, below);

        vertexScratch.clear();
        vertexScratch.asFloatBuffer().put(gridFloats);
        String failure = vertexSlots[imageIndex].write(vertexScratch);
        return failure == null ? null : "vertex upload failed: " + failure;
    }

    /** The luminance the horizon haze brightens toward. */
    private static float brightness(float[] rgb) {
        return Math.min(1f, 0.3f + (rgb[0] + rgb[1] + rgb[2]) / 3f);
    }

    private void blitToSwapchain(org.lwjgl.vulkan.VkCommandBuffer commandBuffer,
                                 int imageIndex) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageBlit.Buffer region = VkImageBlit.calloc(1, stack);
            region.get(0).srcSubresource()
                    .aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                    .mipLevel(0).baseArrayLayer(0).layerCount(1);
            region.get(0).srcOffsets(0).set(0, 0, 0);
            region.get(0).srcOffsets(1).set(target.width(), target.height(), 1);
            region.get(0).dstSubresource()
                    .aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                    .mipLevel(0).baseArrayLayer(0).layerCount(1);
            region.get(0).dstOffsets(0).set(0, 0, 0);
            region.get(0).dstOffsets(1).set(swapchain.width(), swapchain.height(), 1);

            VK10.vkCmdBlitImage(commandBuffer,
                    target.color().handle(), VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    swapchain.image(imageIndex), VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    region, VK10.VK_FILTER_LINEAR);
        }
    }

    // ---- setup ----

    private String initialize(long window, int width, int height, float scale) {
        if (context == null || context.selectedDevice() == null) {
            return "Vulkan is unavailable: " + (context == null ? "no context" : context.detail());
        }
        LogicalDevice device = context.computeDevice();
        if (device == null || !device.isUsable()) {
            return "No usable Vulkan device.";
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
        // The layer must never pace the game; see the overlay bridge for the
        // measurement behind this.
        MacObjC.send(metalLayer, MacObjC.sel("setDisplaySyncEnabled:"), 0L);
        // Width and height sizable, so the layer tracks the content view
        // between our per-frame size polls.
        MacObjC.send(metalLayer, MacObjC.sel("setAutoresizingMask:"), 18L);
        MacObjC.sendRect(metalLayer, MacObjC.sel("setFrame:"), 0, 0, width, height);
        MacObjC.sendDouble(metalLayer, MacObjC.sel("setContentsScale:"), scale);
        MacObjC.sendSize(metalLayer, MacObjC.sel("setDrawableSize:"),
                width * (double) scale, height * (double) scale);
        MacObjC.send(backingLayer, MacObjC.sel("addSublayer:"), metalLayer);

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkMetalSurfaceCreateInfoEXT createInfo = VkMetalSurfaceCreateInfoEXT.calloc(stack)
                    .sType(EXTMetalSurface.VK_STRUCTURE_TYPE_METAL_SURFACE_CREATE_INFO_EXT);
            MemoryUtil.memPutAddress(
                    createInfo.address() + VkMetalSurfaceCreateInfoEXT.PLAYER, metalLayer);
            LongBuffer pSurface = stack.mallocLong(1);
            int result = EXTMetalSurface.vkCreateMetalSurfaceEXT(
                    context.instance().instance(), createInfo, null, pSurface);
            if (result != VK10.VK_SUCCESS) {
                return "vkCreateMetalSurfaceEXT failed: " + VulkanResult.describe(result);
            }
            surface = pSurface.get(0);
        }

        if (!Swapchain.supportsPresentation(context, surface, device.computeQueueFamily())) {
            return "The queue family cannot present to the window surface.";
        }
        int pixelWidth = Math.round(width * scale);
        int pixelHeight = Math.round(height * scale);
        swapchain = Swapchain.create(device, surface, pixelWidth, pixelHeight, true);
        if (swapchain == null) {
            return "Swapchain creation failed on the window surface.";
        }
        allocator = new DeviceMemory(device);
        commands = CommandPool.create(device);
        if (commands == null) {
            return "Command pool creation failed.";
        }
        initGpuTiming(device);

        String renderFailure = createRenderResources(device, pixelWidth, pixelHeight);
        if (renderFailure != null) {
            return renderFailure;
        }

        layerWidth = width;
        layerHeight = height;
        layerScale = scale;
        initialized = true;
        LOGGER.info("Vulkan window presenter up: {}x{} points at {}x scale "
                + "({}x{} pixels), full-window CAMetalLayer. The game window is "
                + "now drawn by Vulkan.", width, height, scale, pixelWidth, pixelHeight);
        return null;
    }

    /**
     * Timestamp queries, if the device meters them. MoltenVK reports a
     * timestampPeriod on Apple GPUs; a zero period means unsupported, and the
     * report then says so instead of substituting CPU time (plan honesty
     * rule).
     */
    private void initGpuTiming(LogicalDevice device) {
        org.lwjgl.vulkan.VkPhysicalDeviceProperties properties =
                org.lwjgl.vulkan.VkPhysicalDeviceProperties.calloc();
        try {
            VK10.vkGetPhysicalDeviceProperties(context.selectedHandle(), properties);
            timestampPeriodNs = properties.limits().timestampPeriod();
            if (timestampPeriodNs <= 0) {
                return;
            }
            try (MemoryStack stack = MemoryStack.stackPush()) {
                org.lwjgl.vulkan.VkQueryPoolCreateInfo createInfo =
                        org.lwjgl.vulkan.VkQueryPoolCreateInfo.calloc(stack)
                                .sType(VK10.VK_STRUCTURE_TYPE_QUERY_POOL_CREATE_INFO)
                                .queryType(VK10.VK_QUERY_TYPE_TIMESTAMP)
                                .queryCount(QUERY_SLOTS * QUERIES_PER_SLOT);
                LongBuffer handle = stack.mallocLong(1);
                if (VK10.vkCreateQueryPool(context.computeDevice().device(),
                        createInfo, null, handle) == VK10.VK_SUCCESS) {
                    queryPool = handle.get(0);
                }
            }
        } finally {
            properties.free();
        }
    }

    /** Read one completed slot's frame timestamps into the GPU report. */
    private void readGpuTimings(int slot, int passCount) {
        if (queryPool == VK10.VK_NULL_HANDLE) {
            return;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            java.nio.LongBuffer results = stack.mallocLong(2);
            int result = VK10.vkGetQueryPoolResults(
                    context.computeDevice().device(), queryPool,
                    slot * QUERIES_PER_SLOT, 2,
                    results, Long.BYTES,
                    VK10.VK_QUERY_RESULT_64_BIT);
            if (result != VK10.VK_SUCCESS) {
                return;
            }
            double ms = (results.get(1) - results.get(0))
                    * timestampPeriodNs / 1_000_000.0;
            java.util.Map<String, Double> gpu = new LinkedHashMap<>();
            gpu.put("frame", Math.round(ms * 1000.0) / 1000.0);
            lastGpuPassMs = gpu;
        }
    }

    private String createRenderResources(LogicalDevice device, int width, int height) {
        int depthFormat = GpuImage.chooseDepthFormat(context.selectedHandle());
        if (depthFormat == VK10.VK_FORMAT_UNDEFINED) {
            return "No usable depth format for the sky target.";
        }
        target = RenderTarget.create(device, allocator, width, height,
                VK10.VK_FORMAT_R8G8B8A8_UNORM, depthFormat,
                RenderTarget.chooseMode(context.selectedDevice()),
                new float[]{0f, 0f, 0f, 1f});
        if (target == null) {
            return "Sky render target creation failed.";
        }

        long vertexModule = SceneRenderer.compileVertexShader(context, device);
        long fragmentModule = SceneRenderer.compileFragmentShader(context, device);
        if (vertexModule == VK10.VK_NULL_HANDLE
                || fragmentModule == VK10.VK_NULL_HANDLE) {
            if (vertexModule != VK10.VK_NULL_HANDLE) {
                VK10.vkDestroyShaderModule(device.device(), vertexModule, null);
            }
            if (fragmentModule != VK10.VK_NULL_HANDLE) {
                VK10.vkDestroyShaderModule(device.device(), fragmentModule, null);
            }
            return "The sky shaders did not compile; see the log.";
        }
        pipeline = GraphicsPipeline.create(device, target,
                vertexModule, fragmentModule, context.pipelineCacheHandle());
        if (pipeline == null) {
            return "Sky pipeline creation failed.";
        }

        terrainPipeline = TerrainPipeline.create(context, device, target,
                context.pipelineCacheHandle(), false);
        if (terrainPipeline == null) {
            return "Terrain pipeline creation failed.";
        }
        translucentPipeline = TerrainPipeline.create(context, device, target,
                context.pipelineCacheHandle(), true);
        if (translucentPipeline == null) {
            return "Translucent pipeline creation failed.";
        }
        sodiumPipeline = com.novacraftshader.core.SodiumChunkPipeline.create(
                context, device, target, context.pipelineCacheHandle());
        if (sodiumPipeline == null) {
            return "Sodium chunk pipeline creation failed.";
        }
        sodiumTranslucentPipeline = com.novacraftshader.core.SodiumChunkPipeline.create(
                context, device, target, context.pipelineCacheHandle(), true);
        if (sodiumTranslucentPipeline == null) {
            return "Sodium translucent pipeline creation failed.";
        }
        sodiumAtlasBound = false;
        for (com.novacraftshader.core.EntityPipeline.Kind kind
                : com.novacraftshader.core.EntityPipeline.Kind.values()) {
            com.novacraftshader.core.EntityPipeline created =
                    com.novacraftshader.core.EntityPipeline.create(
                            context, device, target, context.pipelineCacheHandle(), kind);
            if (created == null) {
                return "Immediate pipeline creation failed for " + kind + ".";
            }
            immediatePipelines.put(kind, created);
        }
        ImmediateMirror.setPipeline(immediatePipelines.get(
                com.novacraftshader.core.EntityPipeline.Kind.ENTITY));
        if (entityPushScratch == null) {
            entityPushScratch = MemoryUtil.memAlloc(
                    com.novacraftshader.core.EntityPipeline.PUSH_CONSTANT_BYTES);
        }
        // A fresh pipeline means a fresh descriptor set; the atlas must be
        // written into it again before the next terrain draw.
        atlasBound = false;

        int vertexBytes = SkyGrid.FLOAT_COUNT * Float.BYTES;
        vertexSlots = new GpuBuffer[swapchain.imageCount()];
        for (int i = 0; i < vertexSlots.length; i++) {
            vertexSlots[i] = GpuBuffer.create(device, allocator, vertexBytes,
                    VK10.VK_BUFFER_USAGE_VERTEX_BUFFER_BIT, DeviceMemory.Use.HOST_UPLOAD);
            if (vertexSlots[i] == null) {
                return "Sky vertex buffer creation failed.";
            }
        }
        vertexScratch = MemoryUtil.memAlloc(vertexBytes);
        if (pushScratch == null) {
            pushScratch = MemoryUtil.memAlloc(TerrainPipeline.PUSH_CONSTANT_BYTES);
        }
        if (sodiumPushScratch == null) {
            sodiumPushScratch = MemoryUtil.memAlloc(
                    com.novacraftshader.core.SodiumChunkPipeline.PUSH_CONSTANT_BYTES);
        }
        return null;
    }

    private String resize(int width, int height, float scale) {
        // Wait for in-flight work before the resources go away under it.
        while (!inFlight.isEmpty()) {
            CommandPool.Submission submission = inFlight.pollFirst();
            submission.await(CommandPool.DEFAULT_TIMEOUT_NANOS);
            submission.close();
        }
        int pixelWidth = Math.round(width * scale);
        int pixelHeight = Math.round(height * scale);
        MacObjC.sendRect(metalLayer, MacObjC.sel("setFrame:"), 0, 0, width, height);
        MacObjC.sendDouble(metalLayer, MacObjC.sel("setContentsScale:"), scale);
        MacObjC.sendSize(metalLayer, MacObjC.sel("setDrawableSize:"),
                width * (double) scale, height * (double) scale);
        if (!swapchain.recreate(pixelWidth, pixelHeight)) {
            return "swapchain recreation failed at " + pixelWidth + "x" + pixelHeight;
        }

        // The pipeline bakes the viewport and the target its extent, so both
        // follow the window.
        LogicalDevice device = context.computeDevice();
        closeRenderResources();
        String failure = createRenderResources(device, pixelWidth, pixelHeight);
        if (failure != null) {
            return failure;
        }

        layerWidth = width;
        layerHeight = height;
        layerScale = scale;
        LOGGER.info("Window presenter resized to {}x{} points at {}x",
                width, height, scale);
        return null;
    }
}
