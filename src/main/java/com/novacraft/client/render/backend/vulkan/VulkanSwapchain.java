package com.novacraft.client.render.backend.vulkan;

import com.mojang.logging.LogUtils;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;
import org.slf4j.Logger;

import java.nio.IntBuffer;
import java.nio.LongBuffer;

import static com.novacraft.client.render.backend.vulkan.VulkanUtil.vkCheck;

/**
 * Manages Vulkan swapchain creation, image acquisition, and presentation.
 */
public final class VulkanSwapchain {

    private static final Logger LOGGER = LogUtils.getLogger();

    private final VulkanDevice vulkanDevice;

    private long surface = VK12.VK_NULL_HANDLE;
    private long swapchain = VK12.VK_NULL_HANDLE;
    private long[] images;
    private long[] imageViews;
    private int imageFormat;
    private int extent_width;
    private int extent_height;

    public VulkanSwapchain(VulkanDevice vulkanDevice) {
        this.vulkanDevice = vulkanDevice;
    }

    /**
     * Set the surface handle (created externally via GLFW or platform-specific API).
     */
    public void setSurface(long surface) {
        this.surface = surface;
    }

    /**
     * Create the swapchain.
     * @param width desired width
     * @param height desired height
     */
    public void create(int width, int height) {
        VkPhysicalDevice physDevice = vulkanDevice.getPhysicalDevice();
        VkDevice device = vulkanDevice.getDevice();

        try (MemoryStack stack = MemoryStack.stackPush()) {
            // Query surface capabilities
            VkSurfaceCapabilitiesKHR capabilities = VkSurfaceCapabilitiesKHR.calloc(stack);
            vkCheck(KHRSurface.vkGetPhysicalDeviceSurfaceCapabilitiesKHR(physDevice, surface, capabilities),
                    "vkGetPhysicalDeviceSurfaceCapabilitiesKHR");

            // Choose surface format
            IntBuffer formatCount = stack.mallocInt(1);
            KHRSurface.vkGetPhysicalDeviceSurfaceFormatsKHR(physDevice, surface, formatCount, null);
            VkSurfaceFormatKHR.Buffer formats = VkSurfaceFormatKHR.calloc(formatCount.get(0), stack);
            KHRSurface.vkGetPhysicalDeviceSurfaceFormatsKHR(physDevice, surface, formatCount, formats);

            VkSurfaceFormatKHR chosenFormat = formats.get(0); // default
            for (int i = 0; i < formatCount.get(0); i++) {
                if (formats.get(i).format() == VK12.VK_FORMAT_B8G8R8A8_SRGB &&
                        formats.get(i).colorSpace() == KHRSurface.VK_COLOR_SPACE_SRGB_NONLINEAR_KHR) {
                    chosenFormat = formats.get(i);
                    break;
                }
            }
            imageFormat = chosenFormat.format();

            // Choose present mode (prefer mailbox for triple buffering)
            IntBuffer presentModeCount = stack.mallocInt(1);
            KHRSurface.vkGetPhysicalDeviceSurfacePresentModesKHR(physDevice, surface, presentModeCount, null);
            IntBuffer presentModes = stack.mallocInt(presentModeCount.get(0));
            KHRSurface.vkGetPhysicalDeviceSurfacePresentModesKHR(physDevice, surface, presentModeCount, presentModes);

            int presentMode = KHRSurface.VK_PRESENT_MODE_FIFO_KHR; // guaranteed available
            for (int i = 0; i < presentModeCount.get(0); i++) {
                if (presentModes.get(i) == KHRSurface.VK_PRESENT_MODE_MAILBOX_KHR) {
                    presentMode = KHRSurface.VK_PRESENT_MODE_MAILBOX_KHR;
                    break;
                }
            }

            // Choose extent
            if (capabilities.currentExtent().width() != 0xFFFFFFFF) {
                extent_width = capabilities.currentExtent().width();
                extent_height = capabilities.currentExtent().height();
            } else {
                extent_width = Math.max(capabilities.minImageExtent().width(),
                        Math.min(capabilities.maxImageExtent().width(), width));
                extent_height = Math.max(capabilities.minImageExtent().height(),
                        Math.min(capabilities.maxImageExtent().height(), height));
            }

            // Image count (prefer triple buffering)
            int imageCount = capabilities.minImageCount() + 1;
            if (capabilities.maxImageCount() > 0) {
                imageCount = Math.min(imageCount, capabilities.maxImageCount());
            }

            // Create swapchain
            VkSwapchainCreateInfoKHR createInfo = VkSwapchainCreateInfoKHR.calloc(stack)
                    .sType(KHRSwapchain.VK_STRUCTURE_TYPE_SWAPCHAIN_CREATE_INFO_KHR)
                    .surface(surface)
                    .minImageCount(imageCount)
                    .imageFormat(imageFormat)
                    .imageColorSpace(chosenFormat.colorSpace())
                    .imageArrayLayers(1)
                    .imageUsage(VK12.VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT)
                    .imageSharingMode(VK12.VK_SHARING_MODE_EXCLUSIVE)
                    .preTransform(capabilities.currentTransform())
                    .compositeAlpha(KHRSurface.VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR)
                    .presentMode(presentMode)
                    .clipped(true)
                    .oldSwapchain(VK12.VK_NULL_HANDLE);

            createInfo.imageExtent().width(extent_width).height(extent_height);

            // Handle different queue families
            if (vulkanDevice.getGraphicsQueueFamily() != vulkanDevice.getPresentQueueFamily()) {
                createInfo.imageSharingMode(VK12.VK_SHARING_MODE_CONCURRENT);
                createInfo.pQueueFamilyIndices(stack.ints(
                        vulkanDevice.getGraphicsQueueFamily(),
                        vulkanDevice.getPresentQueueFamily()));
            }

            LongBuffer pSwapchain = stack.mallocLong(1);
            vkCheck(KHRSwapchain.vkCreateSwapchainKHR(device, createInfo, null, pSwapchain),
                    "vkCreateSwapchainKHR");
            swapchain = pSwapchain.get(0);

            // Get swapchain images
            IntBuffer imgCount = stack.mallocInt(1);
            KHRSwapchain.vkGetSwapchainImagesKHR(device, swapchain, imgCount, null);
            LongBuffer pImages = stack.mallocLong(imgCount.get(0));
            KHRSwapchain.vkGetSwapchainImagesKHR(device, swapchain, imgCount, pImages);

            images = new long[imgCount.get(0)];
            for (int i = 0; i < imgCount.get(0); i++) {
                images[i] = pImages.get(i);
            }

            // Create image views
            createImageViews(device, stack);

            LOGGER.info("Vulkan swapchain created: {}x{}, {} images, format {}",
                    extent_width, extent_height, images.length, imageFormat);
        }
    }

    private void createImageViews(VkDevice device, MemoryStack stack) {
        imageViews = new long[images.length];

        for (int i = 0; i < images.length; i++) {
            VkImageViewCreateInfo viewInfo = VkImageViewCreateInfo.calloc(stack)
                    .sType(VK12.VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO)
                    .image(images[i])
                    .viewType(VK12.VK_IMAGE_VIEW_TYPE_2D)
                    .format(imageFormat);

            viewInfo.components()
                    .r(VK12.VK_COMPONENT_SWIZZLE_IDENTITY)
                    .g(VK12.VK_COMPONENT_SWIZZLE_IDENTITY)
                    .b(VK12.VK_COMPONENT_SWIZZLE_IDENTITY)
                    .a(VK12.VK_COMPONENT_SWIZZLE_IDENTITY);

            viewInfo.subresourceRange()
                    .aspectMask(VK12.VK_IMAGE_ASPECT_COLOR_BIT)
                    .baseMipLevel(0)
                    .levelCount(1)
                    .baseArrayLayer(0)
                    .layerCount(1);

            LongBuffer pView = stack.mallocLong(1);
            vkCheck(VK12.vkCreateImageView(device, viewInfo, null, pView), "vkCreateImageView");
            imageViews[i] = pView.get(0);
        }
    }

    /**
     * Acquire the next swapchain image.
     * @param semaphore semaphore to signal when image is available
     * @return image index, or -1 if swapchain needs recreation
     */
    public int acquireNextImage(long semaphore) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer pIndex = stack.mallocInt(1);
            int result = KHRSwapchain.vkAcquireNextImageKHR(
                    vulkanDevice.getDevice(), swapchain, Long.MAX_VALUE,
                    semaphore, VK12.VK_NULL_HANDLE, pIndex);

            if (result == KHRSwapchain.VK_ERROR_OUT_OF_DATE_KHR) {
                return -1; // needs recreation
            }
            if (result != VK12.VK_SUCCESS && result != KHRSwapchain.VK_SUBOPTIMAL_KHR) {
                throw new RuntimeException("Failed to acquire swapchain image: " +
                        VulkanUtil.vkResultToString(result));
            }
            return pIndex.get(0);
        }
    }

    /**
     * Present the rendered image.
     * @param renderFinishedSemaphore semaphore to wait on before presenting
     * @param imageIndex index of the image to present
     * @return true if successful, false if swapchain needs recreation
     */
    public boolean present(long renderFinishedSemaphore, int imageIndex) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPresentInfoKHR presentInfo = VkPresentInfoKHR.calloc(stack)
                    .sType(KHRSwapchain.VK_STRUCTURE_TYPE_PRESENT_INFO_KHR)
                    .pWaitSemaphores(stack.longs(renderFinishedSemaphore))
                    .swapchainCount(1)
                    .pSwapchains(stack.longs(swapchain))
                    .pImageIndices(stack.ints(imageIndex));

            int result = KHRSwapchain.vkQueuePresentKHR(vulkanDevice.getPresentQueue(), presentInfo);

            if (result == KHRSwapchain.VK_ERROR_OUT_OF_DATE_KHR || result == KHRSwapchain.VK_SUBOPTIMAL_KHR) {
                return false;
            }
            if (result != VK12.VK_SUCCESS) {
                throw new RuntimeException("Failed to present: " + VulkanUtil.vkResultToString(result));
            }
            return true;
        }
    }

    public void destroy() {
        VkDevice device = vulkanDevice.getDevice();
        if (imageViews != null) {
            for (long view : imageViews) {
                VK12.vkDestroyImageView(device, view, null);
            }
            imageViews = null;
        }
        if (swapchain != VK12.VK_NULL_HANDLE) {
            KHRSwapchain.vkDestroySwapchainKHR(device, swapchain, null);
            swapchain = VK12.VK_NULL_HANDLE;
        }
    }

    public long getSwapchain() { return swapchain; }
    public long[] getImages() { return images; }
    public long[] getImageViews() { return imageViews; }
    public int getImageFormat() { return imageFormat; }
    public int getWidth() { return extent_width; }
    public int getHeight() { return extent_height; }
    public int getImageCount() { return images != null ? images.length : 0; }
}
