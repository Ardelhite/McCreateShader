package com.novacraft.client.render.backend.vulkan;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.LongBuffer;
import java.util.function.Consumer;

import static com.novacraft.client.render.backend.vulkan.VulkanUtil.vkCheck;

/**
 * Manages Vulkan command pool and command buffer allocation.
 */
public final class VulkanCommandPool {

    private final VulkanDevice vulkanDevice;
    private long commandPool = VK12.VK_NULL_HANDLE;

    public VulkanCommandPool(VulkanDevice vulkanDevice) {
        this.vulkanDevice = vulkanDevice;
    }

    public void create() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkCommandPoolCreateInfo poolInfo = VkCommandPoolCreateInfo.calloc(stack)
                    .sType(VK12.VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO)
                    .flags(VK12.VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT)
                    .queueFamilyIndex(vulkanDevice.getGraphicsQueueFamily());

            LongBuffer pPool = stack.mallocLong(1);
            vkCheck(VK12.vkCreateCommandPool(vulkanDevice.getDevice(), poolInfo, null, pPool),
                    "vkCreateCommandPool");
            commandPool = pPool.get(0);
        }
    }

    /**
     * Allocate command buffers.
     * @param count number of command buffers to allocate
     * @return array of command buffers
     */
    public VkCommandBuffer[] allocateCommandBuffers(int count) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkCommandBufferAllocateInfo allocInfo = VkCommandBufferAllocateInfo.calloc(stack)
                    .sType(VK12.VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO)
                    .commandPool(commandPool)
                    .level(VK12.VK_COMMAND_BUFFER_LEVEL_PRIMARY)
                    .commandBufferCount(count);

            PointerBuffer pBuffers = stack.mallocPointer(count);
            vkCheck(VK12.vkAllocateCommandBuffers(vulkanDevice.getDevice(), allocInfo, pBuffers),
                    "vkAllocateCommandBuffers");

            VkCommandBuffer[] buffers = new VkCommandBuffer[count];
            for (int i = 0; i < count; i++) {
                buffers[i] = new VkCommandBuffer(pBuffers.get(i), vulkanDevice.getDevice());
            }
            return buffers;
        }
    }

    /**
     * Submit a single-time command (for transfers, layout transitions, etc.).
     */
    public void submitSingleTimeCommand(Consumer<VkCommandBuffer> recorder) {
        VkCommandBuffer[] cmd = allocateCommandBuffers(1);
        VkCommandBuffer commandBuffer = cmd[0];

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkCommandBufferBeginInfo beginInfo = VkCommandBufferBeginInfo.calloc(stack)
                    .sType(VK12.VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO)
                    .flags(VK12.VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT);

            vkCheck(VK12.vkBeginCommandBuffer(commandBuffer, beginInfo), "vkBeginCommandBuffer");

            recorder.accept(commandBuffer);

            vkCheck(VK12.vkEndCommandBuffer(commandBuffer), "vkEndCommandBuffer");

            VkSubmitInfo submitInfo = VkSubmitInfo.calloc(stack)
                    .sType(VK12.VK_STRUCTURE_TYPE_SUBMIT_INFO)
                    .pCommandBuffers(stack.pointers(commandBuffer));

            vkCheck(VK12.vkQueueSubmit(vulkanDevice.getGraphicsQueue(), submitInfo, VK12.VK_NULL_HANDLE),
                    "vkQueueSubmit");
            VK12.vkQueueWaitIdle(vulkanDevice.getGraphicsQueue());
        }

        // Free the temporary command buffer
        VK12.vkFreeCommandBuffers(vulkanDevice.getDevice(), commandPool,
                commandBuffer);
    }

    public void destroy() {
        if (commandPool != VK12.VK_NULL_HANDLE) {
            VK12.vkDestroyCommandPool(vulkanDevice.getDevice(), commandPool, null);
            commandPool = VK12.VK_NULL_HANDLE;
        }
    }

    public long getCommandPool() { return commandPool; }
}
