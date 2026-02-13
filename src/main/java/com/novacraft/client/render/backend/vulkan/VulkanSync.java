package com.novacraft.client.render.backend.vulkan;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.LongBuffer;

import static com.novacraft.client.render.backend.vulkan.VulkanUtil.vkCheck;

/**
 * Manages Vulkan synchronization primitives: semaphores, fences, frame synchronization.
 */
public final class VulkanSync {

    public static final int MAX_FRAMES_IN_FLIGHT = 2;

    private final VulkanDevice vulkanDevice;

    private long[] imageAvailableSemaphores;
    private long[] renderFinishedSemaphores;
    private long[] inFlightFences;
    private int currentFrame = 0;

    public VulkanSync(VulkanDevice vulkanDevice) {
        this.vulkanDevice = vulkanDevice;
    }

    public void create() {
        imageAvailableSemaphores = new long[MAX_FRAMES_IN_FLIGHT];
        renderFinishedSemaphores = new long[MAX_FRAMES_IN_FLIGHT];
        inFlightFences = new long[MAX_FRAMES_IN_FLIGHT];

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkSemaphoreCreateInfo semaphoreInfo = VkSemaphoreCreateInfo.calloc(stack)
                    .sType(VK12.VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO);

            VkFenceCreateInfo fenceInfo = VkFenceCreateInfo.calloc(stack)
                    .sType(VK12.VK_STRUCTURE_TYPE_FENCE_CREATE_INFO)
                    .flags(VK12.VK_FENCE_CREATE_SIGNALED_BIT); // Start signaled so first frame doesn't block

            LongBuffer pHandle = stack.mallocLong(1);

            for (int i = 0; i < MAX_FRAMES_IN_FLIGHT; i++) {
                vkCheck(VK12.vkCreateSemaphore(vulkanDevice.getDevice(), semaphoreInfo, null, pHandle),
                        "vkCreateSemaphore");
                imageAvailableSemaphores[i] = pHandle.get(0);

                vkCheck(VK12.vkCreateSemaphore(vulkanDevice.getDevice(), semaphoreInfo, null, pHandle),
                        "vkCreateSemaphore");
                renderFinishedSemaphores[i] = pHandle.get(0);

                vkCheck(VK12.vkCreateFence(vulkanDevice.getDevice(), fenceInfo, null, pHandle),
                        "vkCreateFence");
                inFlightFences[i] = pHandle.get(0);
            }
        }
    }

    /**
     * Wait for the current frame's fence to be signaled.
     */
    public void waitForFrame() {
        VK12.vkWaitForFences(vulkanDevice.getDevice(), inFlightFences[currentFrame],
                true, Long.MAX_VALUE);
    }

    /**
     * Reset the current frame's fence.
     */
    public void resetFence() {
        VK12.vkResetFences(vulkanDevice.getDevice(), inFlightFences[currentFrame]);
    }

    /**
     * Advance to the next frame index.
     */
    public void advanceFrame() {
        currentFrame = (currentFrame + 1) % MAX_FRAMES_IN_FLIGHT;
    }

    public void destroy() {
        VkDevice device = vulkanDevice.getDevice();
        if (imageAvailableSemaphores != null) {
            for (int i = 0; i < MAX_FRAMES_IN_FLIGHT; i++) {
                VK12.vkDestroySemaphore(device, imageAvailableSemaphores[i], null);
                VK12.vkDestroySemaphore(device, renderFinishedSemaphores[i], null);
                VK12.vkDestroyFence(device, inFlightFences[i], null);
            }
        }
    }

    public int getCurrentFrame() { return currentFrame; }
    public long getImageAvailableSemaphore() { return imageAvailableSemaphores[currentFrame]; }
    public long getRenderFinishedSemaphore() { return renderFinishedSemaphores[currentFrame]; }
    public long getInFlightFence() { return inFlightFences[currentFrame]; }
}
