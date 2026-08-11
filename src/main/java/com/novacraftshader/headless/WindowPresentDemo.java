package com.novacraftshader.headless;

import com.novacraftshader.core.CommandPool;
import com.novacraftshader.core.DeviceMemory;
import com.novacraftshader.core.GpuBuffer;
import com.novacraftshader.core.LogicalDevice;
import com.novacraftshader.core.RenderTarget;
import com.novacraftshader.core.Swapchain;
import com.novacraftshader.core.VulkanContext;
import com.novacraftshader.core.VulkanProbe;
import com.novacraftshader.core.VulkanResult;
import com.novacraftshader.graphics.SceneRenderer;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWNativeCocoa;
import org.lwjgl.system.JNI;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.system.Platform;
import org.lwjgl.system.macosx.ObjCRuntime;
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
import java.util.Arrays;

/**
 * Puts a Vulkan-rendered image into a real window with no OpenGL anywhere.
 *
 * <p>This is the vertical slice the Metal plan's Phase 1 turns on
 * (mac_metal_plan.md section 16.3): a {@code GLFW_NO_API} window, a
 * {@code CAMetalLayer} attached to its content view, a
 * {@code VK_EXT_metal_surface} on that layer, and the existing {@link Swapchain}
 * presenting into it through MoltenVK. Every prior phase rendered offscreen or
 * to a headless surface; the one thing they could not prove is the one thing
 * that killed the OpenGL bridge -- getting pixels onto the screen. This proves
 * it, without writing a line of Objective-C++.
 *
 * <p>What it establishes when it runs:
 *
 * <ul>
 *   <li>Minecraft's window does not have to be an OpenGL window for this mod
 *       to put an image on screen. The 17 ms/frame bridge is not the only
 *       route.</li>
 *   <li>The presentation cost of the Vulkan-to-Metal path, measured, as the
 *       floor for any future renderer's frame budget.</li>
 * </ul>
 *
 * <p>Run via {@code ./gradlew presentDemo}. macOS requires GLFW to be on the
 * first thread, so the task passes {@code -XstartOnFirstThread}.
 */
public final class WindowPresentDemo {

    private static final Logger LOGGER = LoggerFactory.getLogger(WindowPresentDemo.class);

    private static final int WIDTH = 1280;
    private static final int HEIGHT = 720;

    /** How long the measured loop runs. */
    private static final long MEASURE_SECONDS = 10;

    private WindowPresentDemo() {}

    public static void main(String[] args) {
        if (Platform.get() != Platform.MACOSX) {
            // The point of this demo is the macOS path. On Linux and Windows
            // the equivalent is glfwCreateWindowSurface, which the loader
            // handles without any of this.
            LOGGER.error("This demo demonstrates the macOS CAMetalLayer route "
                    + "and only runs there.");
            System.exit(2);
        }

        if (!GLFW.glfwInit()) {
            LOGGER.error("GLFW would not initialise");
            System.exit(1);
        }

        try {
            System.exit(run());
        } finally {
            GLFW.glfwTerminate();
        }
    }

    private static int run() {
        // NO_API is the entire experiment: a window with no OpenGL context at
        // all, which is what Minecraft's window would become under the Metal
        // plan. If presentation works here, OpenGL was never load-bearing.
        GLFW.glfwWindowHint(GLFW.GLFW_CLIENT_API, GLFW.GLFW_NO_API);
        GLFW.glfwWindowHint(GLFW.GLFW_RESIZABLE, GLFW.GLFW_FALSE);

        long window = GLFW.glfwCreateWindow(WIDTH, HEIGHT,
                "NovaCraftShader - Vulkan presentation without OpenGL", 0, 0);
        if (window == 0) {
            LOGGER.error("Window creation failed");
            return 1;
        }

        try {
            VulkanProbe.ProbeResult probe = VulkanProbe.run(null,
                    "present-demo", "none", "none");
            try (VulkanContext context = probe.context()) {
                if (context.selectedDevice() == null) {
                    LOGGER.error("No Vulkan device: {}", context.detail());
                    return 1;
                }
                return present(window, context);
            }
        } finally {
            GLFW.glfwDestroyWindow(window);
        }
    }

    private static int present(long window, VulkanContext context) {
        LogicalDevice device = context.computeDevice();
        if (device == null || !device.isUsable()) {
            LOGGER.error("No usable device");
            return 1;
        }

        long layer = attachMetalLayer(window);
        if (layer == 0) {
            LOGGER.error("Could not attach a CAMetalLayer to the window");
            return 1;
        }

        long surface = createSurface(context, layer);
        if (surface == VK10.VK_NULL_HANDLE) {
            return 1;
        }

        try {
            if (!Swapchain.supportsPresentation(context, surface,
                    device.computeQueueFamily())) {
                LOGGER.error("The queue family cannot present to the Metal surface");
                return 1;
            }

            // IMMEDIATE, because the number wanted here is what the renderer
            // and presentation cost, not the display's refresh rate.
            try (Swapchain swapchain = Swapchain.create(device, surface,
                    WIDTH, HEIGHT, true);
                 DeviceMemory allocator = new DeviceMemory(device)) {

                if (swapchain == null) {
                    LOGGER.error("Swapchain creation failed on the Metal surface");
                    return 1;
                }
                LOGGER.info("Swapchain on CAMetalLayer: {}x{}, {} images, format {}, "
                                + "present mode {} (2=FIFO, 0=IMMEDIATE)",
                        swapchain.width(), swapchain.height(), swapchain.imageCount(),
                        swapchain.format(), swapchain.presentMode());

                return renderLoop(context, device, allocator, swapchain, window);
            }
        } finally {
            KHRSurface.vkDestroySurfaceKHR(context.instance().instance(), surface, null);
        }
    }

    private static int renderLoop(VulkanContext context, LogicalDevice device,
                                  DeviceMemory allocator, Swapchain swapchain,
                                  long window) {
        // The test scene, rendered once by the machinery every phase before
        // this one already proved. The loop below only moves the pixels; that
        // is deliberate, because presentation is the only unproven part.
        SceneRenderer.Image image = SceneRenderer.render(context,
                RenderTarget.chooseMode(context.selectedDevice()),
                swapchain.width(), swapchain.height());
        if (image == null) {
            LOGGER.error("The test scene did not render; see the log");
            return 1;
        }

        try (CommandPool commands = CommandPool.create(device);
             GpuBuffer pixels = uploadPixels(device, allocator, image, swapchain.format())) {
            if (commands == null || pixels == null) {
                return 1;
            }

            long deadline = System.nanoTime() + MEASURE_SECONDS * 1_000_000_000L;
            long[] frameNanos = new long[200_000];
            int frames = 0;
            long previous = 0;

            while (System.nanoTime() < deadline && !GLFW.glfwWindowShouldClose(window)) {
                GLFW.glfwPollEvents();

                int imageIndex = swapchain.acquire(2_000_000_000L);
                if (imageIndex < 0) {
                    LOGGER.error("Frame {}: image acquisition failed", frames);
                    return 1;
                }

                String failure = copyToSwapchainImage(
                        commands, swapchain, imageIndex, pixels, image);
                if (failure != null) {
                    LOGGER.error("Frame {}: {}", frames, failure);
                    return 1;
                }

                if (!swapchain.present(imageIndex)) {
                    LOGGER.error("Frame {}: the swapchain went out of date", frames);
                    return 1;
                }

                long now = System.nanoTime();
                if (previous != 0 && frames < frameNanos.length) {
                    frameNanos[frames] = now - previous;
                }
                previous = now;
                frames++;
            }

            report(Arrays.copyOf(frameNanos, Math.max(0, frames - 1)));
            return 0;
        }
    }

    // ---- the two macOS-specific pieces ----

    /**
     * Give the window's content view a {@code CAMetalLayer}.
     *
     * <p>Four Objective-C messages, sent through LWJGL's bundled
     * {@code objc_msgSend} binding: {@code [CAMetalLayer layer]},
     * {@code [nsWindow contentView]}, {@code [view setLayer:]},
     * {@code [view setWantsLayer:YES]}. This is everything the Metal plan's
     * "JNI + Objective-C++ bridge" has to do for presentation to work -- worth
     * knowing before budgeting a native build for it.
     */
    private static long attachMetalLayer(long window) {
        long objcMsgSend = ObjCRuntime.getLibrary().getFunctionAddress("objc_msgSend");
        // The class has to come from QuartzCore's own symbol table.
        // objc_getClass finds it only after something has realised the class,
        // and nothing in a plain JVM process has; messaging the unrealised
        // handle aborts with "attempt to use unknown class".
        long layerClass;
        try {
            layerClass = org.lwjgl.system.macosx.MacOSXLibrary
                    .getWithIdentifier("com.apple.QuartzCore")
                    .getFunctionAddress("OBJC_CLASS_$_CAMetalLayer");
        } catch (Throwable t) {
            LOGGER.error("QuartzCore could not be loaded: {}", t.toString());
            return 0;
        }
        if (layerClass == 0) {
            return 0;
        }
        // alloc/init rather than the +layer convenience: +layer autoreleases
        // its result, and a JVM thread has no autorelease pool to keep it alive.
        // alloc/init transfers ownership and needs no pool.
        long layer = JNI.invokePPP(layerClass, ObjCRuntime.sel_getUid("alloc"), objcMsgSend);
        layer = JNI.invokePPP(layer, ObjCRuntime.sel_getUid("init"), objcMsgSend);
        long nsWindow = GLFWNativeCocoa.glfwGetCocoaWindow(window);
        if (layer == 0 || nsWindow == 0) {
            return 0;
        }

        long contentView = JNI.invokePPP(nsWindow,
                ObjCRuntime.sel_getUid("contentView"), objcMsgSend);
        if (contentView == 0) {
            return 0;
        }

        JNI.invokePPPV(contentView, ObjCRuntime.sel_getUid("setLayer:"), layer, objcMsgSend);
        // BOOL is one byte; passing 1 in the argument register reads as YES.
        JNI.invokePPPV(contentView, ObjCRuntime.sel_getUid("setWantsLayer:"), 1L, objcMsgSend);
        LOGGER.info("CAMetalLayer attached to the GLFW_NO_API window's content view");
        return layer;
    }

    private static long createSurface(VulkanContext context, long layer) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkMetalSurfaceCreateInfoEXT createInfo = VkMetalSurfaceCreateInfoEXT.calloc(stack)
                    .sType(EXTMetalSurface.VK_STRUCTURE_TYPE_METAL_SURFACE_CREATE_INFO_EXT);
            // The struct field must hold the layer pointer itself. LWJGL types
            // it as a PointerBuffer, and a buffer allocated to hold the layer
            // puts the buffer's address in the struct instead -- MoltenVK then
            // reads the buffer's first eight bytes as an isa and aborts with
            // "attempt to use unknown class <layer address>". Writing the field
            // directly sidesteps the wrapper.
            org.lwjgl.system.MemoryUtil.memPutAddress(
                    createInfo.address() + VkMetalSurfaceCreateInfoEXT.PLAYER, layer);

            LongBuffer pSurface = stack.mallocLong(1);
            int result = EXTMetalSurface.vkCreateMetalSurfaceEXT(
                    context.instance().instance(), createInfo, null, pSurface);
            if (result != VK10.VK_SUCCESS) {
                LOGGER.error("vkCreateMetalSurfaceEXT failed: {}",
                        VulkanResult.describe(result));
                return VK10.VK_NULL_HANDLE;
            }
            return pSurface.get(0);
        }
    }

    // ---- pixel transport ----

    /**
     * Stage the rendered scene in a buffer the copy command can read.
     *
     * <p>The scene is RGBA; MoltenVK's swapchains are BGRA. Swizzled once here
     * on the CPU, because the copy command reinterprets rather than converts.
     */
    private static GpuBuffer uploadPixels(LogicalDevice device, DeviceMemory allocator,
                                          SceneRenderer.Image image, int format) {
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
            LOGGER.error("Could not allocate the pixel buffer");
            return null;
        }

        ByteBuffer staging = MemoryUtil.memAlloc(rgba.length);
        try {
            staging.put(rgba).flip();
            String failure = buffer.write(staging);
            if (failure != null) {
                LOGGER.error("Pixel upload failed: {}", failure);
                buffer.close();
                return null;
            }
        } finally {
            MemoryUtil.memFree(staging);
        }
        return buffer;
    }

    private static String copyToSwapchainImage(CommandPool commands, Swapchain swapchain,
                                               int imageIndex, GpuBuffer pixels,
                                               SceneRenderer.Image image) {
        return commands.submitAndSignal(commandBuffer -> {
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
                        Math.min(image.width(), swapchain.width()),
                        Math.min(image.height(), swapchain.height()), 1);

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
        }, swapchain.imageAvailableSemaphore(),
                swapchain.renderFinishedSemaphore(imageIndex));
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

    private static void report(long[] frames) {
        if (frames.length < 2) {
            LOGGER.error("Too few frames to report");
            return;
        }
        long total = 0;
        for (long nanos : frames) {
            total += nanos;
        }
        long[] sorted = frames.clone();
        Arrays.sort(sorted);
        int worstCount = Math.max(1, frames.length / 100);
        long worstTotal = 0;
        for (int i = sorted.length - worstCount; i < sorted.length; i++) {
            worstTotal += sorted[i];
        }

        // The loop is fully serial - acquire, copy, fence wait, present - so
        // this is the floor, not the ceiling. A pipelined renderer overlaps
        // all of it.
        LOGGER.info("PRESENT DEMO RESULT: {} frames in {} s on a GLFW_NO_API window "
                        + "via CAMetalLayer/MoltenVK",
                frames.length, String.format("%.2f", total / 1e9));
        LOGGER.info("  average {} fps, 1% low {} fps, frame p50 {} ms, p99 {} ms, max {} ms",
                String.format("%.0f", frames.length / (total / 1e9)),
                String.format("%.0f", worstCount / (worstTotal / 1e9)),
                String.format("%.3f", sorted[sorted.length / 2] / 1e6),
                String.format("%.3f", sorted[(int) (sorted.length * 0.99)] / 1e6),
                String.format("%.3f", sorted[sorted.length - 1] / 1e6));
    }
}
