package com.novacraft.client.render.backend.vulkan;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.LongBuffer;

import static com.novacraft.client.render.backend.vulkan.VulkanUtil.vkCheck;

/**
 * Manages Vulkan images (textures, depth buffers), layout transitions, and samplers.
 */
public final class VulkanImage {

    private final VulkanDevice vulkanDevice;
    private final VulkanMemory memory;

    private long image = VK12.VK_NULL_HANDLE;
    private long imageMemory = VK12.VK_NULL_HANDLE;
    private long imageView = VK12.VK_NULL_HANDLE;
    private long sampler = VK12.VK_NULL_HANDLE;
    private int format;
    private int width;
    private int height;

    public VulkanImage(VulkanDevice vulkanDevice, VulkanMemory memory) {
        this.vulkanDevice = vulkanDevice;
        this.memory = memory;
    }

    /**
     * Create a 2D image.
     */
    public void create(int width, int height, int format, int usage, int memoryProperties) {
        this.width = width;
        this.height = height;
        this.format = format;
        VkDevice device = vulkanDevice.getDevice();

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageCreateInfo imageInfo = VkImageCreateInfo.calloc(stack)
                    .sType(VK12.VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO)
                    .imageType(VK12.VK_IMAGE_TYPE_2D)
                    .format(format)
                    .mipLevels(1)
                    .arrayLayers(1)
                    .samples(VK12.VK_SAMPLE_COUNT_1_BIT)
                    .tiling(VK12.VK_IMAGE_TILING_OPTIMAL)
                    .usage(usage)
                    .sharingMode(VK12.VK_SHARING_MODE_EXCLUSIVE)
                    .initialLayout(VK12.VK_IMAGE_LAYOUT_UNDEFINED);
            imageInfo.extent().width(width).height(height).depth(1);

            LongBuffer pImage = stack.mallocLong(1);
            vkCheck(VK12.vkCreateImage(device, imageInfo, null, pImage), "vkCreateImage");
            image = pImage.get(0);

            // Allocate memory
            VkMemoryRequirements memReqs = VkMemoryRequirements.calloc(stack);
            VK12.vkGetImageMemoryRequirements(device, image, memReqs);
            imageMemory = memory.allocate(memReqs, memoryProperties);
            vkCheck(VK12.vkBindImageMemory(device, image, imageMemory, 0), "vkBindImageMemory");
        }
    }

    /**
     * Create an image view.
     */
    public void createView(int aspectMask) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageViewCreateInfo viewInfo = VkImageViewCreateInfo.calloc(stack)
                    .sType(VK12.VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO)
                    .image(image)
                    .viewType(VK12.VK_IMAGE_VIEW_TYPE_2D)
                    .format(format);

            viewInfo.subresourceRange()
                    .aspectMask(aspectMask)
                    .baseMipLevel(0)
                    .levelCount(1)
                    .baseArrayLayer(0)
                    .layerCount(1);

            LongBuffer pView = stack.mallocLong(1);
            vkCheck(VK12.vkCreateImageView(vulkanDevice.getDevice(), viewInfo, null, pView),
                    "vkCreateImageView");
            imageView = pView.get(0);
        }
    }

    /**
     * Create a sampler with common settings.
     */
    public void createSampler(boolean enableAnisotropy) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkSamplerCreateInfo samplerInfo = VkSamplerCreateInfo.calloc(stack)
                    .sType(VK12.VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO)
                    .magFilter(VK12.VK_FILTER_NEAREST)
                    .minFilter(VK12.VK_FILTER_NEAREST)
                    .mipmapMode(VK12.VK_SAMPLER_MIPMAP_MODE_LINEAR)
                    .addressModeU(VK12.VK_SAMPLER_ADDRESS_MODE_REPEAT)
                    .addressModeV(VK12.VK_SAMPLER_ADDRESS_MODE_REPEAT)
                    .addressModeW(VK12.VK_SAMPLER_ADDRESS_MODE_REPEAT)
                    .mipLodBias(0.0f)
                    .anisotropyEnable(enableAnisotropy)
                    .maxAnisotropy(enableAnisotropy ? 16.0f : 1.0f)
                    .compareEnable(false)
                    .minLod(0.0f)
                    .maxLod(0.0f)
                    .borderColor(VK12.VK_BORDER_COLOR_INT_OPAQUE_BLACK)
                    .unnormalizedCoordinates(false);

            LongBuffer pSampler = stack.mallocLong(1);
            vkCheck(VK12.vkCreateSampler(vulkanDevice.getDevice(), samplerInfo, null, pSampler),
                    "vkCreateSampler");
            sampler = pSampler.get(0);
        }
    }

    /**
     * Transition image layout using a command buffer.
     */
    public void transitionLayout(VulkanCommandPool commandPool, int oldLayout, int newLayout) {
        commandPool.submitSingleTimeCommand(cmd -> {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack)
                        .sType(VK12.VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER)
                        .oldLayout(oldLayout)
                        .newLayout(newLayout)
                        .srcQueueFamilyIndex(VK12.VK_QUEUE_FAMILY_IGNORED)
                        .dstQueueFamilyIndex(VK12.VK_QUEUE_FAMILY_IGNORED)
                        .image(image);

                barrier.subresourceRange()
                        .aspectMask(VK12.VK_IMAGE_ASPECT_COLOR_BIT)
                        .baseMipLevel(0)
                        .levelCount(1)
                        .baseArrayLayer(0)
                        .layerCount(1);

                int srcStage, dstStage;
                if (oldLayout == VK12.VK_IMAGE_LAYOUT_UNDEFINED &&
                        newLayout == VK12.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL) {
                    barrier.srcAccessMask(0);
                    barrier.dstAccessMask(VK12.VK_ACCESS_TRANSFER_WRITE_BIT);
                    srcStage = VK12.VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT;
                    dstStage = VK12.VK_PIPELINE_STAGE_TRANSFER_BIT;
                } else if (oldLayout == VK12.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL &&
                        newLayout == VK12.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL) {
                    barrier.srcAccessMask(VK12.VK_ACCESS_TRANSFER_WRITE_BIT);
                    barrier.dstAccessMask(VK12.VK_ACCESS_SHADER_READ_BIT);
                    srcStage = VK12.VK_PIPELINE_STAGE_TRANSFER_BIT;
                    dstStage = VK12.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT;
                } else {
                    srcStage = VK12.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT;
                    dstStage = VK12.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT;
                    barrier.srcAccessMask(VK12.VK_ACCESS_MEMORY_WRITE_BIT);
                    barrier.dstAccessMask(VK12.VK_ACCESS_MEMORY_READ_BIT);
                }

                VK12.vkCmdPipelineBarrier(cmd, srcStage, dstStage, 0,
                        null, null, barrier);
            }
        });
    }

    public void destroy() {
        VkDevice device = vulkanDevice.getDevice();
        if (sampler != VK12.VK_NULL_HANDLE) {
            VK12.vkDestroySampler(device, sampler, null);
            sampler = VK12.VK_NULL_HANDLE;
        }
        if (imageView != VK12.VK_NULL_HANDLE) {
            VK12.vkDestroyImageView(device, imageView, null);
            imageView = VK12.VK_NULL_HANDLE;
        }
        if (image != VK12.VK_NULL_HANDLE) {
            VK12.vkDestroyImage(device, image, null);
            image = VK12.VK_NULL_HANDLE;
        }
        if (imageMemory != VK12.VK_NULL_HANDLE) {
            memory.free(imageMemory);
            imageMemory = VK12.VK_NULL_HANDLE;
        }
    }

    public long getImage() { return image; }
    public long getImageView() { return imageView; }
    public long getSampler() { return sampler; }
    public int getFormat() { return format; }
    public int getWidth() { return width; }
    public int getHeight() { return height; }
}
