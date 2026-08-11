package com.novacraftshader.integration;

import com.novacraftshader.core.CommandPool;
import com.novacraftshader.core.DeviceMemory;
import com.novacraftshader.core.GpuBuffer;
import com.novacraftshader.core.GpuImage;
import com.novacraftshader.core.GraphicsPipeline;
import com.novacraftshader.core.LogicalDevice;
import com.novacraftshader.core.RenderTarget;
import com.novacraftshader.core.Swapchain;
import com.novacraftshader.core.VulkanContext;
import com.novacraftshader.core.VulkanResult;
import com.novacraftshader.graphics.SceneRenderer;
import com.novacraftshader.graphics.TestScene;
import com.novacraftshader.platform.MacObjC;
import net.minecraft.client.Minecraft;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import org.lwjgl.glfw.GLFWNativeCocoa;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.system.Platform;
import org.lwjgl.vulkan.EXTMetalSurface;
import org.lwjgl.vulkan.KHRSurface;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkImageBlit;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkMetalSurfaceCreateInfoEXT;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Presents Vulkan output inside Minecraft's own window, bypassing OpenGL.
 *
 * <p>This is the in-game form of what {@code WindowPresentDemo} proved
 * standalone, and the piece that retires the CPU bridge. {@link VulkanBridge}
 * moves pixels through host memory -- render, read back, convert, upload as a
 * GL texture -- at 17 ms per 2560x1440 frame. This class instead attaches a
 * {@code CAMetalLayer} as a sublayer of the game window's content view and
 * lets MoltenVK present straight into it. The pixels never cross host memory
 * and never touch OpenGL.
 *
 * <p>The overlay is rendered live: every presented frame runs the test-scene
 * pipeline into a persistent offscreen target -- the green quad spinning so
 * motion is visible -- and blits the result into the swapchain image on the
 * GPU. The blit also converts RGBA to whatever the surface prefers and scales
 * to the drawable, so no CPU swizzle or staging survives from the static
 * first version. This is the smallest true render loop: per-frame vertex
 * upload, draw, blit, present, all pipelined without a single host wait.
 *
 * <p>Why a sublayer can coexist with the game: since Mojave, AppKit backs
 * every view with a Core Animation layer, and Minecraft's GL output already
 * reaches the screen through that layer. A Metal sublayer on top is composited
 * by the window server like any other layer. Nothing about the GL context is
 * touched, which keeps the section 9.1 guarantee: Minecraft draws exactly as
 * it always did, in the region the overlay does not cover.
 *
 * <p>This is also the riskiest assumption of the Metal plan's Phase 1 -- that
 * Metal presentation and the game's GL can share one window -- reduced to
 * something that can be switched on in a running game and looked at.
 *
 * <p>Dev/test only, macOS only, and never touched unless the TestController
 * asks for it.
 */
public final class MetalLayerBridge {

    private static final Logger LOGGER = LoggerFactory.getLogger(MetalLayerBridge.class);

    /** Consecutive present failures tolerated before the bridge turns itself off. */
    private static final int FAILURE_LIMIT = 3;

    /** How many recent frame costs the report averages over. */
    private static final int COST_WINDOW = 240;

    private final VulkanContext context;

    private volatile boolean enabled;
    private long metalLayer;
    private long surface = VK10.VK_NULL_HANDLE;
    private Swapchain swapchain;
    private DeviceMemory allocator;
    private CommandPool commands;
    private RenderTarget target;
    private GraphicsPipeline pipeline;

    /**
     * One vertex buffer per swapchain image, indexed by the acquired image.
     *
     * <p>The CPU rewrites the vertices every frame while earlier frames may
     * still be reading theirs on the GPU. Slotting by image index makes the
     * reuse safe with no wait: image i can only be re-acquired after its
     * previous present was consumed, which is after the submission that read
     * slot i completed -- the same ordering the per-image render-finished
     * semaphores already rely on.
     */
    private GpuBuffer[] vertexSlots;
    private ByteBuffer vertexScratch;
    private long startedNanos;
    private int imageWidth;
    private int imageHeight;

    private final long[] recentCostNanos = new long[COST_WINDOW];
    private long presented;
    private long skipped;

    /**
     * Submissions whose fences have not been seen complete yet.
     *
     * <p>The whole point of the frame path is that the game thread never
     * waits. MoltenVK reports acquisition as immediately successful and defers
     * the real drawable wait into the submitted work, so a fence wait here
     * blocks for the compositor -- measured as 5 ms per frame and the game
     * pinned to the refresh rate. Instead the fence is polled on later frames
     * and the submission kept alive until it reports done.
     */
    private final java.util.ArrayDeque<CommandPool.Submission> inFlight =
            new java.util.ArrayDeque<>();
    private int consecutiveFailures;
    private volatile String lastError;

    public MetalLayerBridge(VulkanContext context) {
        this.context = context;
    }

    /** Start listening for frames. Presentation only happens while enabled. */
    public void register(IEventBus gameBus) {
        gameBus.addListener(this::onFrame);
    }

    public boolean isEnabled() {
        return enabled;
    }

    /**
     * Attach the layer and start presenting. Render thread only.
     *
     * @param width  overlay width in points
     * @param height overlay height in points
     * @return null on success, or the reason it failed
     */
    public String enable(int width, int height) {
        if (Platform.get() != Platform.MACOSX) {
            return "The CAMetalLayer route exists only on macOS.";
        }
        if (enabled) {
            return null;
        }
        if (context == null || context.selectedDevice() == null) {
            return "Vulkan is unavailable: " + (context == null ? "no context" : context.detail());
        }
        LogicalDevice device = context.computeDevice();
        if (device == null || !device.isUsable()) {
            return "No usable Vulkan device.";
        }

        String failure = attachLayer(width, height);
        if (failure != null) {
            disable();
            return failure;
        }

        failure = createPresentation(device, width, height);
        if (failure != null) {
            disable();
            return failure;
        }

        presented = 0;
        skipped = 0;
        consecutiveFailures = 0;
        lastError = null;
        enabled = true;
        LOGGER.info("Metal layer bridge on: {}x{} points, presenting through MoltenVK "
                + "into a sublayer of the game window. No OpenGL involved.", width, height);
        return null;
    }

    /** Stop presenting and take the layer back out. Render thread only. */
    public void disable() {
        enabled = false;

        LogicalDevice device = context == null ? null : context.computeDevice();
        if (device != null && device.isUsable()) {
            // Presentation may still hold the swapchain images.
            org.lwjgl.vulkan.VK10.vkDeviceWaitIdle(device.device());
        }
        while (!inFlight.isEmpty()) {
            inFlight.pollFirst().close();
        }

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
        if (pipeline != null) {
            pipeline.close();
            pipeline = null;
        }
        if (target != null) {
            target.close();
            target = null;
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
    }

    /** What the bridge has done so far, for the TestController. */
    public Map<String, Object> report() {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("enabled", enabled);
        report.put("presentedFrames", presented);
        report.put("skippedFrames", skipped);
        report.put("overlaySize", swapchain == null ? null
                : swapchain.width() + "x" + swapchain.height());
        report.put("presentMode", swapchain == null ? null : swapchain.presentMode());
        long count = Math.min(presented, COST_WINDOW);
        if (count > 0) {
            long total = 0;
            for (int i = 0; i < count; i++) {
                total += recentCostNanos[i];
            }
            report.put("avgPresentCostMs",
                    Math.round(total / (double) count / 1_000.0) / 1000.0);
        }
        report.put("lastError", lastError);
        return report;
    }

    // ---- per-frame ----

    private void onFrame(RenderFrameEvent.Post event) {
        if (!enabled) {
            return;
        }

        long started = System.nanoTime();
        String failure = presentOnce();
        long cost = System.nanoTime() - started;

        if (failure == SKIPPED) {
            skipped++;
            return;
        }
        if (failure == null) {
            recentCostNanos[(int) (presented % COST_WINDOW)] = cost;
            presented++;
            consecutiveFailures = 0;
            return;
        }

        lastError = failure;
        consecutiveFailures++;
        if (consecutiveFailures >= FAILURE_LIMIT) {
            LOGGER.error("Metal layer bridge: {} consecutive failures, last: {}. "
                    + "Turning itself off; Minecraft is unaffected.", FAILURE_LIMIT, failure);
            disable();
        }
    }

    /** {@link #presentOnce()} outcome: nothing to do this frame. */
    private static final String SKIPPED = "__skipped__";

    /**
     * Minimum time between presents.
     *
     * <p>A drawable returns to the layer's pool only when the compositor
     * consumes one, once per display refresh. Present more often than that and
     * the call blocks inside the driver for the missing drawable -- measured at
     * 5 ms per frame, which pinned the game to the refresh rate. Presenting at
     * most once per refresh interval means a drawable has always come back by
     * the time one is asked for. The screen cannot show more frames than this
     * either way; the game's own frame rate stays untouched.
     */
    private static final long PRESENT_INTERVAL_NANOS = 8_000_000L;

    private long lastPresentNanos;

    private String presentOnce() {
        long now = System.nanoTime();
        if (now - lastPresentNanos < PRESENT_INTERVAL_NANOS) {
            return SKIPPED;
        }

        // Reclaim finished work first; never wait for it.
        while (!inFlight.isEmpty() && inFlight.peekFirst().isComplete()) {
            inFlight.pollFirst().close();
        }
        // Every submission still in flight holds a swapchain image, and there
        // are only imageCount of them. Submitting past that point would make
        // the copy below wait inside the driver for the compositor.
        if (inFlight.size() >= Math.max(1, swapchain.imageCount() - 1)) {
            return SKIPPED;
        }

        int imageIndex = swapchain.acquire(0);
        if (imageIndex == Swapchain.ACQUIRE_NOT_READY) {
            return SKIPPED;
        }
        if (imageIndex < 0) {
            // Usually a resize made the swapchain stale. Rebuild at the same
            // overlay size and let the next frame use it.
            if (swapchain.recreate(imageWidth, imageHeight)) {
                return "swapchain was out of date; recreated";
            }
            return "image acquisition failed and recreation did not help";
        }

        String vertexFailure = writeAnimatedVertices(imageIndex);
        if (vertexFailure != null) {
            return vertexFailure;
        }
        GpuBuffer sceneVertices = vertexSlots[imageIndex];

        CommandPool.Submission submission = commands.submitAsync(commandBuffer -> {
            // The previous frame may still be in flight, and it reads this
            // colour image (the blit) and uses this depth image (the tests).
            // Fence both against this frame's clears -- write-after-read needs
            // only the execution ordering. Doing the colour transition here,
            // with real source stages, also replaces the TOP_OF_PIPE one that
            // dynamic rendering would otherwise record inside begin().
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
            pipeline.draw(commandBuffer, sceneVertices, TestScene.vertexCount());
            target.end(commandBuffer);

            // A render pass already leaves the colour image in TRANSFER_SRC as
            // its final layout, making this bookkeeping only; with dynamic
            // rendering the barrier is recorded here.
            target.color().transition(commandBuffer,
                    VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    VK10.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT,
                    VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                    VK10.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT,
                    VK10.VK_ACCESS_TRANSFER_READ_BIT);

            transition(commandBuffer, swapchain.image(imageIndex),
                    VK10.VK_IMAGE_LAYOUT_UNDEFINED,
                    VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    VK10.VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
                    VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                    0, VK10.VK_ACCESS_TRANSFER_WRITE_BIT);

            // The blit is what removes the last CPU touch: it scales the scene
            // to the drawable and converts RGBA to the surface's channel order
            // on the GPU, which the static version did by swizzling bytes in
            // host memory.
            blitToSwapchain(commandBuffer, imageIndex);

            transition(commandBuffer, swapchain.image(imageIndex),
                    VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    org.lwjgl.vulkan.KHRSwapchain.VK_IMAGE_LAYOUT_PRESENT_SRC_KHR,
                    VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                    VK10.VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,
                    VK10.VK_ACCESS_TRANSFER_WRITE_BIT, 0);
        }, swapchain.imageAvailableSemaphore(), swapchain.renderFinishedSemaphore(imageIndex));

        if (submission == null) {
            return "the copy could not be submitted; see the log";
        }
        inFlight.addLast(submission);

        if (!swapchain.present(imageIndex)) {
            return "presentation reported the swapchain out of date";
        }
        lastPresentNanos = now;
        return null;
    }

    // ---- setup ----

    private String attachLayer(int width, int height) {
        long layerClass = MacObjC.classIn("com.apple.QuartzCore", "CAMetalLayer");
        if (layerClass == 0) {
            return "CAMetalLayer could not be resolved from QuartzCore.";
        }

        long nsWindow = GLFWNativeCocoa.glfwGetCocoaWindow(
                Minecraft.getInstance().getWindow().getWindow());
        if (nsWindow == 0) {
            return "The game window has no NSWindow.";
        }
        long contentView = MacObjC.send(nsWindow, MacObjC.sel("contentView"));
        if (contentView == 0) {
            return "The game window has no content view.";
        }

        // Since Mojave every view is layer-backed, so this is already present;
        // asking wantsLayer first covers a hypothetical non-layered window.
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

        // The layer must not pace the game. displaySyncEnabled defaults to
        // YES, which makes nextDrawable wait for the display -- measured as the
        // whole game throttling from 578 to 120 fps the moment the overlay went
        // up, IMMEDIATE present mode notwithstanding. MoltenVK's acquire sits
        // on nextDrawable, so the sync has to be turned off on the layer itself.
        MacObjC.send(metalLayer, MacObjC.sel("setDisplaySyncEnabled:"), 0L);

        // Bottom-left corner: AppKit layers use a bottom-left origin unless the
        // view flips them, and the corner keeps the game view mostly visible.
        MacObjC.sendRect(metalLayer, MacObjC.sel("setFrame:"), 8, 8, width, height);
        MacObjC.send(backingLayer, MacObjC.sel("addSublayer:"), metalLayer);
        return null;
    }

    private String createPresentation(LogicalDevice device, int width, int height) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkMetalSurfaceCreateInfoEXT createInfo = VkMetalSurfaceCreateInfoEXT.calloc(stack)
                    .sType(EXTMetalSurface.VK_STRUCTURE_TYPE_METAL_SURFACE_CREATE_INFO_EXT);
            // The field holds the layer pointer itself; see WindowPresentDemo
            // for what the PointerBuffer setter does wrong.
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
            return "The queue family cannot present to the layer surface.";
        }

        // IMMEDIATE: a FIFO present would block the game's render thread until
        // the display consumed the overlay, throttling Minecraft to the refresh
        // rate. The overlay must never pace the game.
        swapchain = Swapchain.create(device, surface, width, height, true);
        if (swapchain == null) {
            return "Swapchain creation failed on the layer surface.";
        }
        imageWidth = swapchain.width();
        imageHeight = swapchain.height();

        allocator = new DeviceMemory(device);
        commands = CommandPool.create(device);
        if (commands == null) {
            return "Command pool creation failed.";
        }

        int depthFormat = GpuImage.chooseDepthFormat(context.selectedHandle());
        if (depthFormat == VK10.VK_FORMAT_UNDEFINED) {
            return "No usable depth format for the overlay target.";
        }
        if (!GpuImage.supportsColorAttachmentAndTransfer(
                context.selectedHandle(), VK10.VK_FORMAT_R8G8B8A8_UNORM)) {
            return "R8G8B8A8_UNORM cannot be rendered to and copied from here.";
        }
        target = RenderTarget.create(device, allocator, imageWidth, imageHeight,
                VK10.VK_FORMAT_R8G8B8A8_UNORM, depthFormat,
                RenderTarget.chooseMode(context.selectedDevice()), TestScene.CLEAR_COLOR);
        if (target == null) {
            return "Overlay render target creation failed.";
        }

        long vertexModule = SceneRenderer.compileVertexShader(context, device);
        long fragmentModule = SceneRenderer.compileFragmentShader(context, device);
        if (vertexModule == VK10.VK_NULL_HANDLE
                || fragmentModule == VK10.VK_NULL_HANDLE) {
            // The pipeline owns both modules once created; before that, a
            // half-compiled pair is this method's to destroy.
            if (vertexModule != VK10.VK_NULL_HANDLE) {
                VK10.vkDestroyShaderModule(device.device(), vertexModule, null);
            }
            if (fragmentModule != VK10.VK_NULL_HANDLE) {
                VK10.vkDestroyShaderModule(device.device(), fragmentModule, null);
            }
            return "The overlay shaders did not compile; see the log.";
        }
        pipeline = GraphicsPipeline.create(device, target,
                vertexModule, fragmentModule, context.pipelineCacheHandle());
        if (pipeline == null) {
            return "Overlay pipeline creation failed.";
        }

        int vertexBytes = TestScene.vertices().length * Float.BYTES;
        vertexSlots = new GpuBuffer[swapchain.imageCount()];
        for (int i = 0; i < vertexSlots.length; i++) {
            vertexSlots[i] = GpuBuffer.create(device, allocator, vertexBytes,
                    VK10.VK_BUFFER_USAGE_VERTEX_BUFFER_BIT, DeviceMemory.Use.HOST_UPLOAD);
            if (vertexSlots[i] == null) {
                return "Overlay vertex buffer creation failed.";
            }
        }
        vertexScratch = MemoryUtil.memAlloc(vertexBytes);
        startedNanos = System.nanoTime();
        return null;
    }

    // ---- per-frame scene ----

    /** Angular speed of the green quad. A quarter turn per second. */
    private static final double SPIN_RADIANS_PER_SECOND = Math.PI / 2;

    private String writeAnimatedVertices(int imageIndex) {
        float phase = (float) ((System.nanoTime() - startedNanos)
                * 1e-9 * SPIN_RADIANS_PER_SECOND);
        vertexScratch.clear();
        vertexScratch.asFloatBuffer().put(animatedVertices(phase));
        String failure = vertexSlots[imageIndex].write(vertexScratch);
        return failure == null ? null : "vertex upload failed: " + failure;
    }

    /**
     * The test scene with its green band spun by {@code phase} radians.
     *
     * <p>Colours and depths are untouched, so the depth test stays visible in
     * motion: the band passes over the red and blue halves, never under.
     */
    private float[] animatedVertices(float phase) {
        float[] vertices = TestScene.vertices();
        // The green quad is the middle six vertices; see TestScene.vertices().
        float aspect = imageWidth / (float) imageHeight;
        float centerX = 0.1f;
        float sin = (float) Math.sin(phase);
        float cos = (float) Math.cos(phase);
        for (int i = 6; i < 12; i++) {
            int offset = i * 6;
            // Rotate in screen-proportional space, or the clip-space stretch
            // of a wide overlay would shear the band instead of turning it.
            float x = (vertices[offset] - centerX) * aspect;
            float y = vertices[offset + 1];
            vertices[offset] = (x * cos - y * sin) / aspect + centerX;
            vertices[offset + 1] = x * sin + y * cos;
        }
        return vertices;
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

    /** Shared with {@link WindowVulkanPresenter}, which presents the same way. */
    static void transition(org.lwjgl.vulkan.VkCommandBuffer commandBuffer, long image,
                           int oldLayout, int newLayout,
                           int sourceStage, int destinationStage,
                           int sourceAccess, int destinationAccess) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack);
            barrier.get(0)
                    .sType(VK10.VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER)
                    .oldLayout(oldLayout)
                    .newLayout(newLayout)
                    .srcQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED)
                    .image(image)
                    .srcAccessMask(sourceAccess)
                    .dstAccessMask(destinationAccess);
            barrier.get(0).subresourceRange()
                    .aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                    .baseMipLevel(0).levelCount(1)
                    .baseArrayLayer(0).layerCount(1);

            VK10.vkCmdPipelineBarrier(commandBuffer, sourceStage, destinationStage, 0,
                    null, null, barrier);
        }
    }
}
