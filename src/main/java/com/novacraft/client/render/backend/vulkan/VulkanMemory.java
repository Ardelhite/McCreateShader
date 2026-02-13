package com.novacraft.client.render.backend.vulkan;

import com.mojang.logging.LogUtils;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;
import org.slf4j.Logger;

import java.nio.LongBuffer;

import static com.novacraft.client.render.backend.vulkan.VulkanUtil.vkCheck;

/**
 * Simple Vulkan memory allocator. Allocates device memory for buffers and images.
 * A production allocator would use sub-allocation (VMA-style), but this provides
 * the basic functionality for initial implementation.
 */
public final class VulkanMemory {

    private static final Logger LOGGER = LogUtils.getLogger();

    private final VulkanDevice vulkanDevice;

    public VulkanMemory(VulkanDevice vulkanDevice) {
        this.vulkanDevice = vulkanDevice;
    }

    /**
     * Allocate device memory.
     * @param requirements memory requirements from buffer/image
     * @param properties desired memory properties
     * @return allocated memory handle
     */
    public long allocate(VkMemoryRequirements requirements, int properties) {
        int memoryType = VulkanUtil.findMemoryType(
                requirements.memoryTypeBits(), properties,
                vulkanDevice.getMemoryProperties());

        if (memoryType < 0) {
            throw new RuntimeException("Failed to find suitable memory type");
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkMemoryAllocateInfo allocInfo = VkMemoryAllocateInfo.calloc(stack)
                    .sType(VK12.VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO)
                    .allocationSize(requirements.size())
                    .memoryTypeIndex(memoryType);

            LongBuffer pMemory = stack.mallocLong(1);
            vkCheck(VK12.vkAllocateMemory(vulkanDevice.getDevice(), allocInfo, null, pMemory),
                    "vkAllocateMemory");
            return pMemory.get(0);
        }
    }

    /**
     * Free device memory.
     */
    public void free(long memory) {
        if (memory != VK12.VK_NULL_HANDLE) {
            VK12.vkFreeMemory(vulkanDevice.getDevice(), memory, null);
        }
    }
}
