package com.novacraftshader.core;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkFormatProperties;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkImageViewCreateInfo;
import org.lwjgl.vulkan.VkMemoryRequirements;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.LongBuffer;
import java.util.List;

/**
 * An image, its memory and its view.
 *
 * <p>Tracks its own layout. Vulkan images move between layouts and every
 * transition has to name the one it is coming from; getting that wrong is a
 * validation error at best and a corrupted attachment at worst. Keeping the
 * current layout on the object means callers state where they want to go, not
 * where they think they are.
 *
 * <p>The aspect mask is chosen from the format rather than passed in, because
 * the old implementation this replaces hard-coded {@code COLOR} and then used
 * the same method for depth images.
 */
public final class GpuImage implements AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(GpuImage.class);

    /** Depth formats in preference order. The first one the device supports wins. */
    private static final int[] DEPTH_FORMATS = {
            VK10.VK_FORMAT_D32_SFLOAT,
            VK10.VK_FORMAT_D24_UNORM_S8_UINT,
            VK10.VK_FORMAT_D32_SFLOAT_S8_UINT,
            VK10.VK_FORMAT_D16_UNORM,
    };

    private final LogicalDevice device;
    private final DeviceMemory allocator;
    private final long handle;
    private final long view;
    private final DeviceMemory.Allocation memory;
    private final int format;
    private final int aspect;
    private final int width;
    private final int height;

    private int layout = VK10.VK_IMAGE_LAYOUT_UNDEFINED;

    private GpuImage(LogicalDevice device, DeviceMemory allocator, long handle, long view,
                     DeviceMemory.Allocation memory, int format, int aspect,
                     int width, int height) {
        this.device = device;
        this.allocator = allocator;
        this.handle = handle;
        this.view = view;
        this.memory = memory;
        this.format = format;
        this.aspect = aspect;
        this.width = width;
        this.height = height;
    }

    /**
     * Create a 2D image with a view over it.
     *
     * @param usage {@code VK_IMAGE_USAGE_*} flags
     * @return the image, or null if it could not be created
     */
    public static GpuImage create(LogicalDevice device, DeviceMemory allocator,
                                  int width, int height, int format, int usage) {
        int aspect = aspectFor(format);

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageCreateInfo createInfo = VkImageCreateInfo.calloc(stack)
                    .sType(VK10.VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO)
                    .imageType(VK10.VK_IMAGE_TYPE_2D)
                    .format(format)
                    .mipLevels(1)
                    .arrayLayers(1)
                    .samples(VK10.VK_SAMPLE_COUNT_1_BIT)
                    .tiling(VK10.VK_IMAGE_TILING_OPTIMAL)
                    .usage(usage)
                    .sharingMode(VK10.VK_SHARING_MODE_EXCLUSIVE)
                    .initialLayout(VK10.VK_IMAGE_LAYOUT_UNDEFINED);
            createInfo.extent().width(width).height(height).depth(1);

            LongBuffer pImage = stack.mallocLong(1);
            int result = VK10.vkCreateImage(device.device(), createInfo, null, pImage);
            if (result != VK10.VK_SUCCESS) {
                LOGGER.error("vkCreateImage failed: {}", VulkanResult.describe(result));
                return null;
            }
            long handle = pImage.get(0);

            VkMemoryRequirements requirements = VkMemoryRequirements.malloc(stack);
            VK10.vkGetImageMemoryRequirements(device.device(), handle, requirements);

            DeviceMemory.Allocation memory =
                    allocator.allocate(requirements, DeviceMemory.Use.DEVICE_LOCAL);
            if (memory == null) {
                VK10.vkDestroyImage(device.device(), handle, null);
                return null;
            }

            result = VK10.vkBindImageMemory(device.device(), handle, memory.handle(), 0);
            if (result != VK10.VK_SUCCESS) {
                LOGGER.error("vkBindImageMemory failed: {}", VulkanResult.describe(result));
                allocator.free(memory);
                VK10.vkDestroyImage(device.device(), handle, null);
                return null;
            }

            VkImageViewCreateInfo viewInfo = VkImageViewCreateInfo.calloc(stack)
                    .sType(VK10.VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO)
                    .image(handle)
                    .viewType(VK10.VK_IMAGE_VIEW_TYPE_2D)
                    .format(format);
            viewInfo.subresourceRange()
                    .aspectMask(aspect)
                    .baseMipLevel(0)
                    .levelCount(1)
                    .baseArrayLayer(0)
                    .layerCount(1);

            LongBuffer pView = stack.mallocLong(1);
            result = VK10.vkCreateImageView(device.device(), viewInfo, null, pView);
            if (result != VK10.VK_SUCCESS) {
                LOGGER.error("vkCreateImageView failed: {}", VulkanResult.describe(result));
                allocator.free(memory);
                VK10.vkDestroyImage(device.device(), handle, null);
                return null;
            }

            return new GpuImage(device, allocator, handle, pView.get(0), memory,
                    format, aspect, width, height);
        }
    }

    /**
     * The best depth format this device supports as a depth attachment.
     *
     * <p>Asked of the device rather than assumed. {@code D32_SFLOAT} is very
     * widely available but not universal, and a format that is not a valid
     * attachment fails at pipeline creation with nothing to explain it.
     *
     * @return a depth format, or {@code VK_FORMAT_UNDEFINED} if none qualified
     */
    public static int chooseDepthFormat(VkPhysicalDevice physicalDevice) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            for (int format : DEPTH_FORMATS) {
                VkFormatProperties properties = VkFormatProperties.malloc(stack);
                VK10.vkGetPhysicalDeviceFormatProperties(physicalDevice, format, properties);
                boolean usable = (properties.optimalTilingFeatures()
                        & VK10.VK_FORMAT_FEATURE_DEPTH_STENCIL_ATTACHMENT_BIT) != 0;
                if (usable) {
                    return format;
                }
            }
        }
        LOGGER.error("No depth format among {} is usable as an attachment",
                List.of("D32_SFLOAT", "D24_UNORM_S8_UINT", "D32_SFLOAT_S8_UINT", "D16_UNORM"));
        return VK10.VK_FORMAT_UNDEFINED;
    }

    /** Whether a format can be used as a colour attachment and copied from. */
    public static boolean supportsColorAttachmentAndTransfer(VkPhysicalDevice physicalDevice,
                                                             int format) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkFormatProperties properties = VkFormatProperties.malloc(stack);
            VK10.vkGetPhysicalDeviceFormatProperties(physicalDevice, format, properties);
            // The transfer bits only exist from Vulkan 1.1; before that a
            // colour attachment was implicitly copyable, so their absence on an
            // older implementation is not a refusal.
            int required = VK10.VK_FORMAT_FEATURE_COLOR_ATTACHMENT_BIT
                    | VK11.VK_FORMAT_FEATURE_TRANSFER_SRC_BIT;
            return (properties.optimalTilingFeatures() & required) == required;
        }
    }

    // ---- accessors ----

    public long handle() {
        return handle;
    }

    public long view() {
        return view;
    }

    public int format() {
        return format;
    }

    public int aspect() {
        return aspect;
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    /** The layout this image is currently in, as far as recorded commands go. */
    public int layout() {
        return layout;
    }

    /**
     * Record that something else moved this image, without emitting a barrier.
     *
     * <p>A render pass performs its own layout transitions, described by the
     * attachment's initial and final layouts. The tracked value has to follow
     * along or the next real transition names the wrong source layout.
     *
     * <p>Not the same as {@link #transition}. Trying to use that for
     * bookkeeping produced a barrier with zero stage masks inside a render pass
     * with no self-dependency -- three violations at once, and an image that
     * happened to come out right on the one implementation without a validation
     * layer to say so.
     */
    public void assumeLayout(int currentLayout) {
        this.layout = currentLayout;
    }

    /**
     * Record a transition to a new layout.
     *
     * <p>The source layout comes from what this object remembers, so a caller
     * cannot get it wrong by mistake.
     *
     * @param newLayout       where the image should end up
     * @param sourceStage     pipeline stage that must finish first
     * @param destinationStage pipeline stage that waits
     * @param sourceAccess    accesses that must be visible
     * @param destinationAccess accesses that follow
     */
    public void transition(VkCommandBuffer commandBuffer, int newLayout,
                           int sourceStage, int destinationStage,
                           int sourceAccess, int destinationAccess) {
        if (layout == newLayout) {
            return;
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack);
            barrier.get(0)
                    .sType(VK10.VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER)
                    .oldLayout(layout)
                    .newLayout(newLayout)
                    .srcQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED)
                    .image(handle)
                    .srcAccessMask(sourceAccess)
                    .dstAccessMask(destinationAccess);
            barrier.get(0).subresourceRange()
                    .aspectMask(aspect)
                    .baseMipLevel(0)
                    .levelCount(1)
                    .baseArrayLayer(0)
                    .layerCount(1);

            VK10.vkCmdPipelineBarrier(commandBuffer, sourceStage, destinationStage, 0,
                    null, null, barrier);
        }

        layout = newLayout;
    }

    @Override
    public void close() {
        if (view != VK10.VK_NULL_HANDLE) {
            VK10.vkDestroyImageView(device.device(), view, null);
        }
        if (handle != VK10.VK_NULL_HANDLE) {
            VK10.vkDestroyImage(device.device(), handle, null);
        }
        allocator.free(memory);
    }

    private static int aspectFor(int format) {
        return switch (format) {
            case VK10.VK_FORMAT_D32_SFLOAT, VK10.VK_FORMAT_D16_UNORM ->
                    VK10.VK_IMAGE_ASPECT_DEPTH_BIT;
            case VK10.VK_FORMAT_D24_UNORM_S8_UINT, VK10.VK_FORMAT_D32_SFLOAT_S8_UINT ->
                    // Stencil is present in these formats, but nothing here uses
                    // it, and a view may only name the aspects it will read.
                    VK10.VK_IMAGE_ASPECT_DEPTH_BIT;
            default -> VK10.VK_IMAGE_ASPECT_COLOR_BIT;
        };
    }
}
