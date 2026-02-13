package com.novacraft.client.render.backend.vulkan;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;

import static com.novacraft.client.render.backend.vulkan.VulkanUtil.vkCheck;

/**
 * Manages Vulkan buffer creation, memory binding, and staging uploads.
 */
public final class VulkanBuffer {

    private final VulkanDevice vulkanDevice;
    private final VulkanMemory memory;

    private long buffer = VK12.VK_NULL_HANDLE;
    private long deviceMemory = VK12.VK_NULL_HANDLE;
    private long size;

    public VulkanBuffer(VulkanDevice vulkanDevice, VulkanMemory memory) {
        this.vulkanDevice = vulkanDevice;
        this.memory = memory;
    }

    /**
     * Create a buffer with specified usage and memory properties.
     */
    public void create(long size, int usage, int memoryProperties) {
        this.size = size;
        VkDevice device = vulkanDevice.getDevice();

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferCreateInfo bufferInfo = VkBufferCreateInfo.calloc(stack)
                    .sType(VK12.VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO)
                    .size(size)
                    .usage(usage)
                    .sharingMode(VK12.VK_SHARING_MODE_EXCLUSIVE);

            LongBuffer pBuffer = stack.mallocLong(1);
            vkCheck(VK12.vkCreateBuffer(device, bufferInfo, null, pBuffer), "vkCreateBuffer");
            buffer = pBuffer.get(0);

            // Get memory requirements
            VkMemoryRequirements memReqs = VkMemoryRequirements.calloc(stack);
            VK12.vkGetBufferMemoryRequirements(device, buffer, memReqs);

            // Allocate and bind memory
            deviceMemory = memory.allocate(memReqs, memoryProperties);
            vkCheck(VK12.vkBindBufferMemory(device, buffer, deviceMemory, 0),
                    "vkBindBufferMemory");
        }
    }

    /**
     * Upload data to a host-visible buffer.
     */
    public void upload(ByteBuffer data) {
        VkDevice device = vulkanDevice.getDevice();

        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer pData = stack.mallocPointer(1);
            vkCheck(VK12.vkMapMemory(device, deviceMemory, 0, size, 0, pData),
                    "vkMapMemory");

            ByteBuffer mapped = pData.getByteBuffer(0, (int) size);
            mapped.put(data);
            mapped.flip();

            VK12.vkUnmapMemory(device, deviceMemory);
        }
    }

    /**
     * Upload data through a staging buffer.
     */
    public void uploadViaStaging(ByteBuffer data, VulkanCommandPool commandPool) {
        // Create staging buffer
        VulkanBuffer staging = new VulkanBuffer(vulkanDevice, memory);
        staging.create(data.remaining(), VK12.VK_BUFFER_USAGE_TRANSFER_SRC_BIT,
                VK12.VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK12.VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
        staging.upload(data);

        // Copy staging → device local
        commandPool.submitSingleTimeCommand(cmd -> {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkBufferCopy.Buffer region = VkBufferCopy.calloc(1, stack)
                        .srcOffset(0)
                        .dstOffset(0)
                        .size(data.remaining());
                VK12.vkCmdCopyBuffer(cmd, staging.getBuffer(), buffer, region);
            }
        });

        staging.destroy();
    }

    public void destroy() {
        VkDevice device = vulkanDevice.getDevice();
        if (buffer != VK12.VK_NULL_HANDLE) {
            VK12.vkDestroyBuffer(device, buffer, null);
            buffer = VK12.VK_NULL_HANDLE;
        }
        if (deviceMemory != VK12.VK_NULL_HANDLE) {
            memory.free(deviceMemory);
            deviceMemory = VK12.VK_NULL_HANDLE;
        }
    }

    public long getBuffer() { return buffer; }
    public long getSize() { return size; }
}
