package com.novacraft.client.render.backend.vulkan;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.LongBuffer;

import static com.novacraft.client.render.backend.vulkan.VulkanUtil.vkCheck;

/**
 * Manages Vulkan framebuffer creation (one per swapchain image).
 */
public final class VulkanFramebuffer {

    private final VulkanDevice vulkanDevice;
    private long[] framebuffers;

    public VulkanFramebuffer(VulkanDevice vulkanDevice) {
        this.vulkanDevice = vulkanDevice;
    }

    /**
     * Create framebuffers for each swapchain image.
     * @param swapchain the swapchain providing image views
     * @param renderPass the render pass
     * @param depthImageView the shared depth buffer image view
     */
    public void create(VulkanSwapchain swapchain, long renderPass, long depthImageView) {
        long[] imageViews = swapchain.getImageViews();
        framebuffers = new long[imageViews.length];

        try (MemoryStack stack = MemoryStack.stackPush()) {
            for (int i = 0; i < imageViews.length; i++) {
                LongBuffer attachments = stack.longs(imageViews[i], depthImageView);

                VkFramebufferCreateInfo fbInfo = VkFramebufferCreateInfo.calloc(stack)
                        .sType(VK12.VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO)
                        .renderPass(renderPass)
                        .pAttachments(attachments)
                        .width(swapchain.getWidth())
                        .height(swapchain.getHeight())
                        .layers(1);

                LongBuffer pFb = stack.mallocLong(1);
                vkCheck(VK12.vkCreateFramebuffer(vulkanDevice.getDevice(), fbInfo, null, pFb),
                        "vkCreateFramebuffer");
                framebuffers[i] = pFb.get(0);
            }
        }
    }

    public void destroy() {
        if (framebuffers != null) {
            for (long fb : framebuffers) {
                VK12.vkDestroyFramebuffer(vulkanDevice.getDevice(), fb, null);
            }
            framebuffers = null;
        }
    }

    public long getFramebuffer(int index) { return framebuffers[index]; }
    public int getCount() { return framebuffers != null ? framebuffers.length : 0; }
}
