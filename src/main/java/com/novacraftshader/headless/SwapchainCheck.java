package com.novacraftshader.headless;

import com.novacraftshader.core.CommandPool;
import com.novacraftshader.core.LogicalDevice;
import com.novacraftshader.core.Swapchain;
import com.novacraftshader.core.VulkanContext;
import com.novacraftshader.core.VulkanResult;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.EXTHeadlessSurface;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkHeadlessSurfaceCreateInfoEXT;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Exercises the swapchain without a display.
 *
 * <p>{@code VK_EXT_headless_surface} is a surface with nothing behind it.
 * Presented images go nowhere, but everything up to that point -- format and
 * present mode selection, image acquisition, the semaphores, presentation and
 * recreation at a new size -- behaves exactly as it would against a window.
 *
 * <p>That covers the part of presentation that can be wrong in a way a person
 * looking at a screen would not notice: a semaphore reused across two presents,
 * a resize that leaks the old swapchain, an acquire that is never waited on.
 * What it cannot cover is whether anything appears on a monitor, or fullscreen
 * switching, both of which need a real window.
 *
 * <p>Skipped where the extension is unavailable, which includes macOS.
 */
final class SwapchainCheck {

    private static final Logger LOGGER = LoggerFactory.getLogger(SwapchainCheck.class);

    private static final int INITIAL_WIDTH = 320;
    private static final int INITIAL_HEIGHT = 240;
    private static final int RESIZED_WIDTH = 512;
    private static final int RESIZED_HEIGHT = 384;

    /** Frames presented at each size. */
    private static final int FRAMES = 6;

    private SwapchainCheck() {}

    /**
     * @param ran         whether the check could run here
     * @param passed      whether it succeeded, or true when skipped
     * @param detail      one-line summary
     * @param format      the surface format chosen
     * @param presentMode the present mode chosen
     * @param imageCount  images in the swapchain
     * @param presented   frames presented in total
     * @param failures    what went wrong, empty on success
     */
    record Result(boolean ran, boolean passed, String detail, String format,
                  String presentMode, int imageCount, int presented, List<String> failures) {

        static Result skipped(String detail) {
            return new Result(false, true, detail, null, null, 0, 0, List.of());
        }

        static Result failure(String detail) {
            return new Result(true, false, detail, null, null, 0, 0, List.of(detail));
        }
    }

    static Result run(VulkanContext context) {
        if (context == null || context.selectedDevice() == null) {
            return Result.skipped("No Vulkan device, so there is nothing to present with.");
        }
        if (!context.instance().enabledExtensions()
                .contains(EXTHeadlessSurface.VK_EXT_HEADLESS_SURFACE_EXTENSION_NAME)) {
            return Result.skipped("VK_EXT_headless_surface is unavailable here, so the "
                    + "swapchain cannot be exercised without a window. This is expected on "
                    + "macOS, where MoltenVK does not offer it.");
        }

        LogicalDevice device = context.computeDevice();
        if (device == null || !device.isUsable()) {
            return Result.failure("No usable device.");
        }

        long surface = createHeadlessSurface(context);
        if (surface == VK10.VK_NULL_HANDLE) {
            return Result.failure("Could not create a headless surface.");
        }

        try {
            if (!Swapchain.supportsPresentation(context, surface, device.computeQueueFamily())) {
                return Result.skipped("Queue family " + device.computeQueueFamily()
                        + " cannot present to this surface, so there is nothing to test. "
                        + "A presentation-capable queue would have to be requested at device "
                        + "creation, which the compute phase does not do.");
            }

            List<String> failures = new ArrayList<>();
            int presented = 0;

            try (Swapchain swapchain = Swapchain.create(
                    device, surface, INITIAL_WIDTH, INITIAL_HEIGHT)) {

                if (swapchain == null) {
                    return Result.failure("Swapchain creation failed.");
                }

                CommandPool commands = CommandPool.create(device);
                if (commands == null) {
                    return Result.failure("Could not create a command pool.");
                }

                try {
                    LOGGER.info("Swapchain: {}x{}, {} images, format {}, present mode {}",
                            swapchain.width(), swapchain.height(), swapchain.imageCount(),
                            swapchain.format(), swapchain.presentMode());

                    presented += presentFrames(swapchain, commands, failures, "initial");

                    if (!swapchain.recreate(RESIZED_WIDTH, RESIZED_HEIGHT)) {
                        failures.add("recreating the swapchain at "
                                + RESIZED_WIDTH + "x" + RESIZED_HEIGHT + " failed");
                    } else {
                        LOGGER.info("Recreated at {}x{}, {} images",
                                swapchain.width(), swapchain.height(), swapchain.imageCount());
                        presented += presentFrames(swapchain, commands, failures, "resized");
                    }

                    if (!failures.isEmpty()) {
                        return new Result(true, false,
                                failures.size() + " swapchain failure(s): " + failures.get(0),
                                String.valueOf(swapchain.format()),
                                String.valueOf(swapchain.presentMode()),
                                swapchain.imageCount(), presented, failures);
                    }

                    return new Result(true, true,
                            presented + " frames presented across a resize; acquisition, "
                                    + "presentation and recreation all behaved.",
                            String.valueOf(swapchain.format()),
                            String.valueOf(swapchain.presentMode()),
                            swapchain.imageCount(), presented, List.of());

                } finally {
                    commands.close();
                }
            }

        } catch (Throwable t) {
            LOGGER.error("Swapchain check threw", t);
            return Result.failure("Swapchain check threw: " + t);
        } finally {
            org.lwjgl.vulkan.KHRSurface.vkDestroySurfaceKHR(
                    context.instance().instance(), surface, null);
        }
    }

    /**
     * Acquire, clear and present a handful of frames.
     *
     * <p>Clearing is enough. The point is the presentation machinery, not what
     * is drawn, and a clear exercises the same acquire, layout transition,
     * submit-with-semaphores and present sequence that real rendering would.
     */
    private static int presentFrames(Swapchain swapchain, CommandPool commands,
                                     List<String> failures, String phase) {
        int presented = 0;

        for (int i = 0; i < FRAMES; i++) {
            int imageIndex = swapchain.acquire(2_000_000_000L);
            if (imageIndex < 0) {
                failures.add(phase + " frame " + i + ": could not acquire an image");
                return presented;
            }

            final int index = imageIndex;
            final float shade = (float) i / FRAMES;

            String failure = commands.submitAndSignal(commandBuffer -> {
                transition(commandBuffer, swapchain.image(index),
                        VK10.VK_IMAGE_LAYOUT_UNDEFINED,
                        VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                        VK10.VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
                        VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                        0, VK10.VK_ACCESS_TRANSFER_WRITE_BIT);

                try (MemoryStack stack = MemoryStack.stackPush()) {
                    var clear = org.lwjgl.vulkan.VkClearColorValue.calloc(stack);
                    clear.float32(0, shade).float32(1, 0.2f).float32(2, 1.0f - shade)
                            .float32(3, 1.0f);

                    var range = org.lwjgl.vulkan.VkImageSubresourceRange.calloc(1, stack);
                    range.get(0)
                            .aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                            .baseMipLevel(0).levelCount(1)
                            .baseArrayLayer(0).layerCount(1);

                    VK10.vkCmdClearColorImage(commandBuffer, swapchain.image(index),
                            VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, clear, range);
                }

                transition(commandBuffer, swapchain.image(index),
                        VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                        KHRSwapchainLayout.PRESENT_SRC,
                        VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                        VK10.VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,
                        VK10.VK_ACCESS_TRANSFER_WRITE_BIT, 0);
            }, swapchain.imageAvailableSemaphore(), swapchain.renderFinishedSemaphore(index));

            if (failure != null) {
                failures.add(phase + " frame " + i + ": " + failure);
                return presented;
            }

            if (!swapchain.present(imageIndex)) {
                failures.add(phase + " frame " + i + ": presentation reported the swapchain "
                        + "as out of date");
                return presented;
            }
            presented++;
        }

        return presented;
    }

    /** The layout an image must be in to be presented. */
    private static final class KHRSwapchainLayout {
        static final int PRESENT_SRC = org.lwjgl.vulkan.KHRSwapchain.VK_IMAGE_LAYOUT_PRESENT_SRC_KHR;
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

    private static long createHeadlessSurface(VulkanContext context) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkHeadlessSurfaceCreateInfoEXT createInfo =
                    VkHeadlessSurfaceCreateInfoEXT.calloc(stack)
                            .sType(EXTHeadlessSurface
                                    .VK_STRUCTURE_TYPE_HEADLESS_SURFACE_CREATE_INFO_EXT);

            LongBuffer pSurface = stack.mallocLong(1);
            int result = EXTHeadlessSurface.vkCreateHeadlessSurfaceEXT(
                    context.instance().instance(), createInfo, null, pSurface);
            if (result != VK10.VK_SUCCESS) {
                LOGGER.error("vkCreateHeadlessSurfaceEXT failed: {}",
                        VulkanResult.describe(result));
                return VK10.VK_NULL_HANDLE;
            }
            return pSurface.get(0);
        }
    }
}
