package com.novacraftshader.integration;

import com.novacraftshader.core.CommandPool;
import com.novacraftshader.core.DeviceMemory;
import com.novacraftshader.core.GpuBuffer;
import com.novacraftshader.core.LogicalDevice;
import com.novacraftshader.core.RenderTarget;
import com.novacraftshader.core.Swapchain;
import com.novacraftshader.core.VulkanContext;
import com.novacraftshader.core.VulkanResult;
import com.novacraftshader.graphics.SceneRenderer;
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
import org.lwjgl.vulkan.VkBufferImageCopy;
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
    private GpuBuffer pixels;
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

        if (pixels != null) {
            pixels.close();
            pixels = null;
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

        CommandPool.Submission submission = commands.submitAsync(commandBuffer -> {
            transition(commandBuffer, swapchain.image(imageIndex),
                    VK10.VK_IMAGE_LAYOUT_UNDEFINED,
                    VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    VK10.VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
                    VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                    0, VK10.VK_ACCESS_TRANSFER_WRITE_BIT);

            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkBufferImageCopy.Buffer region = VkBufferImageCopy.calloc(1, stack);
                region.get(0).bufferOffset(0).bufferRowLength(0).bufferImageHeight(0);
                region.get(0).imageSubresource()
                        .aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                        .mipLevel(0).baseArrayLayer(0).layerCount(1);
                region.get(0).imageOffset().set(0, 0, 0);
                region.get(0).imageExtent().set(
                        Math.min(imageWidth, swapchain.width()),
                        Math.min(imageHeight, swapchain.height()), 1);

                VK10.vkCmdCopyBufferToImage(commandBuffer, pixels.handle(),
                        swapchain.image(imageIndex),
                        VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, region);
            }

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

        SceneRenderer.Image image = SceneRenderer.render(context,
                RenderTarget.chooseMode(context.selectedDevice()), imageWidth, imageHeight);
        if (image == null) {
            return "The Vulkan test scene did not render; see the log.";
        }

        pixels = stagePixels(device, image, swapchain.format());
        if (pixels == null) {
            return "Could not stage the scene pixels.";
        }
        return null;
    }

    private GpuBuffer stagePixels(LogicalDevice device, SceneRenderer.Image image, int format) {
        byte[] rgba = image.rgba();
        boolean bgra = format == VK10.VK_FORMAT_B8G8R8A8_UNORM
                || format == VK10.VK_FORMAT_B8G8R8A8_SRGB;
        if (bgra) {
            for (int i = 0; i < rgba.length; i += 4) {
                byte red = rgba[i];
                rgba[i] = rgba[i + 2];
                rgba[i + 2] = red;
            }
        }

        GpuBuffer buffer = GpuBuffer.create(device, allocator, rgba.length,
                VK10.VK_BUFFER_USAGE_TRANSFER_SRC_BIT, DeviceMemory.Use.HOST_UPLOAD);
        if (buffer == null) {
            return null;
        }
        ByteBuffer staging = MemoryUtil.memAlloc(rgba.length);
        try {
            staging.put(rgba).flip();
            if (buffer.write(staging) != null) {
                buffer.close();
                return null;
            }
        } finally {
            MemoryUtil.memFree(staging);
        }
        return buffer;
    }

    private static void transition(org.lwjgl.vulkan.VkCommandBuffer commandBuffer, long image,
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
