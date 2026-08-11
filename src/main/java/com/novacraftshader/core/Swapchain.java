package com.novacraftshader.core;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRSurface;
import org.lwjgl.vulkan.KHRSwapchain;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkExtent2D;
import org.lwjgl.vulkan.VkImageViewCreateInfo;
import org.lwjgl.vulkan.VkPresentInfoKHR;
import org.lwjgl.vulkan.VkSemaphoreCreateInfo;
import org.lwjgl.vulkan.VkSurfaceCapabilitiesKHR;
import org.lwjgl.vulkan.VkSurfaceFormatKHR;
import org.lwjgl.vulkan.VkSwapchainCreateInfoKHR;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.IntBuffer;
import java.nio.LongBuffer;

/**
 * A swapchain and the semaphores that drive presentation.
 *
 * <p>Three things here are easy to get wrong and were wrong in the
 * implementation this replaces:
 *
 * <ul>
 *   <li><b>Presentation support is verified</b> with
 *       {@code vkGetPhysicalDeviceSurfaceSupportKHR} rather than assumed of
 *       whichever queue happened to do graphics.</li>
 *   <li><b>There is one render-finished semaphore per swapchain image</b>, not
 *       per frame in flight. The semaphore a present waits on belongs to the
 *       image being presented, and sizing the array by frames means two
 *       presents can end up waiting on the same one.</li>
 *   <li><b>Recreation passes the old swapchain</b> to {@code oldSwapchain},
 *       which lets the implementation reuse it and is required by some drivers
 *       for a resize not to fail outright.</li>
 * </ul>
 *
 * <p>The surface is not created here. Where it comes from -- a window, a
 * display, or the headless surface used for testing -- is a platform concern.
 */
public final class Swapchain implements AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(Swapchain.class);

    /** How many acquisitions may be outstanding. */
    public static final int FRAMES_IN_FLIGHT = 2;

    private final LogicalDevice device;
    private final long surface;

    private long handle = VK10.VK_NULL_HANDLE;
    private long[] images = new long[0];
    private long[] views = new long[0];
    private long[] imageAvailable = new long[0];
    private long[] renderFinished = new long[0];
    private int format;
    private int presentMode;
    private boolean preferImmediate;
    private int width;
    private int height;
    private int frame;

    private Swapchain(LogicalDevice device, long surface) {
        this.device = device;
        this.surface = surface;
    }

    /**
     * Whether a queue family can present to this surface.
     *
     * <p>Asked, not assumed. A queue that does graphics is usually able to
     * present and occasionally is not, and the failure only shows up at
     * {@code vkQueuePresentKHR}.
     */
    public static boolean supportsPresentation(VulkanContext context, long surface,
                                               int queueFamily) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer supported = stack.mallocInt(1);
            int result = KHRSurface.vkGetPhysicalDeviceSurfaceSupportKHR(
                    context.selectedHandle(), queueFamily, surface, supported);
            return result == VK10.VK_SUCCESS && supported.get(0) == VK10.VK_TRUE;
        }
    }

    /**
     * Create a swapchain on a surface.
     *
     * @param width  desired width; the surface may override it
     * @param height desired height
     * @return the swapchain, or null if it could not be created
     */
    public static Swapchain create(LogicalDevice device, long surface, int width, int height) {
        return create(device, surface, width, height, false);
    }

    /**
     * Create a swapchain, optionally asking for an unthrottled present mode.
     *
     * @param preferImmediate prefer {@code IMMEDIATE} over everything else.
     *                        For measurement only: FIFO waits for the display,
     *                        so a frame-rate measured under it is the refresh
     *                        rate, not the renderer. Tears, by design.
     */
    public static Swapchain create(LogicalDevice device, long surface, int width, int height,
                                   boolean preferImmediate) {
        Swapchain swapchain = new Swapchain(device, surface);
        swapchain.preferImmediate = preferImmediate;
        if (!swapchain.build(width, height, VK10.VK_NULL_HANDLE)) {
            return null;
        }
        return swapchain;
    }

    /**
     * Rebuild at a new size, keeping the surface.
     *
     * <p>What a window resize needs. The old swapchain is handed to the new one
     * rather than destroyed first, so the implementation can carry resources
     * across.
     *
     * @return true if the new swapchain was created
     */
    public boolean recreate(int width, int height) {
        // Everything referencing the old images has to finish first. One of the
        // few places a full device wait is the right tool.
        VK10.vkDeviceWaitIdle(device.device());

        long old = handle;
        destroyViewsAndSemaphores();

        boolean rebuilt = build(width, height, old);

        if (old != VK10.VK_NULL_HANDLE) {
            KHRSwapchain.vkDestroySwapchainKHR(device.device(), old, null);
        }
        return rebuilt;
    }

    // ---- accessors ----

    public long handle() {
        return handle;
    }

    public int imageCount() {
        return images.length;
    }

    public long image(int index) {
        return images[index];
    }

    public long view(int index) {
        return views[index];
    }

    public int format() {
        return format;
    }

    public int presentMode() {
        return presentMode;
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    /** The semaphore signalled when the acquired image is ready to render into. */
    public long imageAvailableSemaphore() {
        return imageAvailable[frame];
    }

    /** The semaphore a present waits on for the given image. */
    public long renderFinishedSemaphore(int imageIndex) {
        return renderFinished[imageIndex];
    }

    /**
     * Acquire the next image.
     *
     * @param timeoutNanos how long to wait for one
     * @return the image index, or -1 when the swapchain needs rebuilding
     */
    /** {@link #acquire} result: the swapchain must be rebuilt. */
    public static final int ACQUIRE_OUT_OF_DATE = -1;

    /**
     * {@link #acquire} result: no image was free within the timeout.
     *
     * <p>Not a fault. Under window-server composition a presented image only
     * returns to the pool when the compositor consumes it, once per display
     * refresh -- so a caller rendering faster than the display sees this on
     * most frames, and the right response is to skip presenting, not to wait.
     * A caller that waits here is choosing to run at the refresh rate.
     */
    public static final int ACQUIRE_NOT_READY = -2;

    public int acquire(long timeoutNanos) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer index = stack.mallocInt(1);
            int result = KHRSwapchain.vkAcquireNextImageKHR(device.device(), handle,
                    timeoutNanos, imageAvailable[frame], VK10.VK_NULL_HANDLE, index);

            if (result == KHRSwapchain.VK_ERROR_OUT_OF_DATE_KHR) {
                return ACQUIRE_OUT_OF_DATE;
            }
            if (result == VK10.VK_NOT_READY || result == VK10.VK_TIMEOUT) {
                return ACQUIRE_NOT_READY;
            }
            if (result != VK10.VK_SUCCESS && result != KHRSwapchain.VK_SUBOPTIMAL_KHR) {
                LOGGER.warn("vkAcquireNextImageKHR failed: {}", VulkanResult.describe(result));
                return ACQUIRE_OUT_OF_DATE;
            }
            return index.get(0);
        }
    }

    /**
     * Present an image.
     *
     * @param imageIndex the image returned by {@link #acquire}
     * @return true if it was presented, false if the swapchain needs rebuilding
     */
    public boolean present(int imageIndex) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPresentInfoKHR presentInfo = VkPresentInfoKHR.calloc(stack)
                    .sType(KHRSwapchain.VK_STRUCTURE_TYPE_PRESENT_INFO_KHR)
                    .pWaitSemaphores(stack.longs(renderFinished[imageIndex]))
                    .swapchainCount(1)
                    .pSwapchains(stack.longs(handle))
                    .pImageIndices(stack.ints(imageIndex));

            int result = device.presentToComputeQueue(presentInfo);
            frame = (frame + 1) % FRAMES_IN_FLIGHT;

            if (result == KHRSwapchain.VK_ERROR_OUT_OF_DATE_KHR
                    || result == KHRSwapchain.VK_SUBOPTIMAL_KHR) {
                return false;
            }
            if (result != VK10.VK_SUCCESS) {
                LOGGER.warn("vkQueuePresentKHR failed: {}", VulkanResult.describe(result));
                return false;
            }
            return true;
        }
    }

    @Override
    public void close() {
        VK10.vkDeviceWaitIdle(device.device());
        destroyViewsAndSemaphores();
        if (handle != VK10.VK_NULL_HANDLE) {
            KHRSwapchain.vkDestroySwapchainKHR(device.device(), handle, null);
            handle = VK10.VK_NULL_HANDLE;
        }
    }

    // ---- construction ----

    private boolean build(int desiredWidth, int desiredHeight, long oldSwapchain) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkSurfaceCapabilitiesKHR capabilities = VkSurfaceCapabilitiesKHR.malloc(stack);
            int result = KHRSurface.vkGetPhysicalDeviceSurfaceCapabilitiesKHR(
                    physicalDevice(), surface, capabilities);
            if (result != VK10.VK_SUCCESS) {
                LOGGER.error("Surface capabilities query failed: {}",
                        VulkanResult.describe(result));
                return false;
            }

            VkSurfaceFormatKHR chosen = chooseFormat(stack);
            if (chosen == null) {
                return false;
            }
            format = chosen.format();
            presentMode = choosePresentMode(stack);

            VkExtent2D extent = capabilities.currentExtent();
            if (extent.width() == 0xFFFFFFFF) {
                // The surface leaves the size to the application; clamp what was
                // asked for to what it will accept.
                width = clamp(desiredWidth, capabilities.minImageExtent().width(),
                        capabilities.maxImageExtent().width());
                height = clamp(desiredHeight, capabilities.minImageExtent().height(),
                        capabilities.maxImageExtent().height());
            } else {
                width = extent.width();
                height = extent.height();
            }

            if (width == 0 || height == 0) {
                LOGGER.info("Surface is zero-sized; nothing to present to yet");
                return false;
            }

            int imageCount = capabilities.minImageCount() + 1;
            if (capabilities.maxImageCount() > 0) {
                imageCount = Math.min(imageCount, capabilities.maxImageCount());
            }

            VkSwapchainCreateInfoKHR createInfo = VkSwapchainCreateInfoKHR.calloc(stack)
                    .sType(KHRSwapchain.VK_STRUCTURE_TYPE_SWAPCHAIN_CREATE_INFO_KHR)
                    .surface(surface)
                    .minImageCount(imageCount)
                    .imageFormat(format)
                    .imageColorSpace(chosen.colorSpace())
                    .imageArrayLayers(1)
                    .imageUsage(VK10.VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT
                            | VK10.VK_IMAGE_USAGE_TRANSFER_DST_BIT)
                    // One queue does everything here, so no sharing is needed.
                    .imageSharingMode(VK10.VK_SHARING_MODE_EXCLUSIVE)
                    .preTransform(capabilities.currentTransform())
                    .compositeAlpha(KHRSurface.VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR)
                    .presentMode(presentMode)
                    .clipped(true)
                    .oldSwapchain(oldSwapchain);
            createInfo.imageExtent().width(width).height(height);

            LongBuffer pSwapchain = stack.mallocLong(1);
            result = KHRSwapchain.vkCreateSwapchainKHR(
                    device.device(), createInfo, null, pSwapchain);
            if (result != VK10.VK_SUCCESS) {
                LOGGER.error("vkCreateSwapchainKHR failed: {}", VulkanResult.describe(result));
                return false;
            }
            handle = pSwapchain.get(0);

            return collectImages(stack) && createSemaphores(stack);
        }
    }

    private boolean collectImages(MemoryStack stack) {
        IntBuffer count = stack.mallocInt(1);
        KHRSwapchain.vkGetSwapchainImagesKHR(device.device(), handle, count, null);

        LongBuffer handles = stack.mallocLong(count.get(0));
        int result = KHRSwapchain.vkGetSwapchainImagesKHR(
                device.device(), handle, count, handles);
        if (result != VK10.VK_SUCCESS) {
            LOGGER.error("vkGetSwapchainImagesKHR failed: {}", VulkanResult.describe(result));
            return false;
        }

        images = new long[count.get(0)];
        views = new long[count.get(0)];
        for (int i = 0; i < images.length; i++) {
            images[i] = handles.get(i);

            VkImageViewCreateInfo viewInfo = VkImageViewCreateInfo.calloc(stack)
                    .sType(VK10.VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO)
                    .image(images[i])
                    .viewType(VK10.VK_IMAGE_VIEW_TYPE_2D)
                    .format(format);
            viewInfo.subresourceRange()
                    .aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                    .baseMipLevel(0)
                    .levelCount(1)
                    .baseArrayLayer(0)
                    .layerCount(1);

            LongBuffer pView = stack.mallocLong(1);
            result = VK10.vkCreateImageView(device.device(), viewInfo, null, pView);
            if (result != VK10.VK_SUCCESS) {
                LOGGER.error("Swapchain image view creation failed: {}",
                        VulkanResult.describe(result));
                return false;
            }
            views[i] = pView.get(0);
        }
        return true;
    }

    private boolean createSemaphores(MemoryStack stack) {
        VkSemaphoreCreateInfo createInfo = VkSemaphoreCreateInfo.calloc(stack)
                .sType(VK10.VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO);

        imageAvailable = new long[FRAMES_IN_FLIGHT];
        // One per image, not per frame. A present waits on the semaphore
        // belonging to the image it presents.
        renderFinished = new long[images.length];

        LongBuffer handleBuffer = stack.mallocLong(1);
        for (int i = 0; i < imageAvailable.length; i++) {
            if (VK10.vkCreateSemaphore(device.device(), createInfo, null, handleBuffer)
                    != VK10.VK_SUCCESS) {
                return false;
            }
            imageAvailable[i] = handleBuffer.get(0);
        }
        for (int i = 0; i < renderFinished.length; i++) {
            if (VK10.vkCreateSemaphore(device.device(), createInfo, null, handleBuffer)
                    != VK10.VK_SUCCESS) {
                return false;
            }
            renderFinished[i] = handleBuffer.get(0);
        }
        frame = 0;
        return true;
    }

    private VkSurfaceFormatKHR chooseFormat(MemoryStack stack) {
        IntBuffer count = stack.mallocInt(1);
        KHRSurface.vkGetPhysicalDeviceSurfaceFormatsKHR(
                physicalDevice(), surface, count, null);
        if (count.get(0) == 0) {
            LOGGER.error("The surface offers no formats");
            return null;
        }

        VkSurfaceFormatKHR.Buffer formats = VkSurfaceFormatKHR.malloc(count.get(0), stack);
        KHRSurface.vkGetPhysicalDeviceSurfaceFormatsKHR(
                physicalDevice(), surface, count, formats);

        // UNORM first: the renderer writes linear bytes, and an SRGB swapchain
        // would re-encode them on the blit -- a uniform midtone lift that made
        // everything visibly paler than the GL output of the same bytes.
        for (int i = 0; i < count.get(0); i++) {
            if (formats.get(i).format() == VK10.VK_FORMAT_B8G8R8A8_UNORM
                    && formats.get(i).colorSpace()
                            == KHRSurface.VK_COLOR_SPACE_SRGB_NONLINEAR_KHR) {
                return formats.get(i);
            }
        }
        for (int i = 0; i < count.get(0); i++) {
            if (formats.get(i).format() == VK10.VK_FORMAT_B8G8R8A8_SRGB
                    && formats.get(i).colorSpace()
                            == KHRSurface.VK_COLOR_SPACE_SRGB_NONLINEAR_KHR) {
                return formats.get(i);
            }
        }
        // Anything the surface offers beats refusing to present.
        return formats.get(0);
    }

    /**
     * FIFO unless mailbox is offered.
     *
     * <p>FIFO is the only mode guaranteed to exist, and it does not tear.
     * Mailbox gives lower latency where it is available.
     */
    private int choosePresentMode(MemoryStack stack) {
        IntBuffer count = stack.mallocInt(1);
        KHRSurface.vkGetPhysicalDeviceSurfacePresentModesKHR(
                physicalDevice(), surface, count, null);
        if (count.get(0) == 0) {
            return KHRSurface.VK_PRESENT_MODE_FIFO_KHR;
        }

        IntBuffer modes = stack.mallocInt(count.get(0));
        KHRSurface.vkGetPhysicalDeviceSurfacePresentModesKHR(
                physicalDevice(), surface, count, modes);

        if (preferImmediate) {
            for (int i = 0; i < count.get(0); i++) {
                if (modes.get(i) == KHRSurface.VK_PRESENT_MODE_IMMEDIATE_KHR) {
                    return KHRSurface.VK_PRESENT_MODE_IMMEDIATE_KHR;
                }
            }
        }
        for (int i = 0; i < count.get(0); i++) {
            if (modes.get(i) == KHRSurface.VK_PRESENT_MODE_MAILBOX_KHR) {
                return KHRSurface.VK_PRESENT_MODE_MAILBOX_KHR;
            }
        }
        return KHRSurface.VK_PRESENT_MODE_FIFO_KHR;
    }

    private void destroyViewsAndSemaphores() {
        for (long view : views) {
            if (view != VK10.VK_NULL_HANDLE) {
                VK10.vkDestroyImageView(device.device(), view, null);
            }
        }
        for (long semaphore : imageAvailable) {
            VK10.vkDestroySemaphore(device.device(), semaphore, null);
        }
        for (long semaphore : renderFinished) {
            VK10.vkDestroySemaphore(device.device(), semaphore, null);
        }
        views = new long[0];
        imageAvailable = new long[0];
        renderFinished = new long[0];
    }

    private org.lwjgl.vulkan.VkPhysicalDevice physicalDevice() {
        return device.device().getPhysicalDevice();
    }

    private static int clamp(int value, int minimum, int maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }
}
