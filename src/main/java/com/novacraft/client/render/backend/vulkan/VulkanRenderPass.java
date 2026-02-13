package com.novacraft.client.render.backend.vulkan;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.LongBuffer;

import static com.novacraft.client.render.backend.vulkan.VulkanUtil.vkCheck;

/**
 * Manages Vulkan render pass creation (color + depth attachments).
 */
public final class VulkanRenderPass {

    private final VulkanDevice vulkanDevice;
    private long renderPass = VK12.VK_NULL_HANDLE;

    public VulkanRenderPass(VulkanDevice vulkanDevice) {
        this.vulkanDevice = vulkanDevice;
    }

    /**
     * Create a render pass with a color attachment and a depth attachment.
     * @param colorFormat swapchain image format
     * @param depthFormat depth buffer format
     */
    public void create(int colorFormat, int depthFormat) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            // Color attachment
            VkAttachmentDescription.Buffer attachments = VkAttachmentDescription.calloc(2, stack);

            attachments.get(0)
                    .format(colorFormat)
                    .samples(VK12.VK_SAMPLE_COUNT_1_BIT)
                    .loadOp(VK12.VK_ATTACHMENT_LOAD_OP_CLEAR)
                    .storeOp(VK12.VK_ATTACHMENT_STORE_OP_STORE)
                    .stencilLoadOp(VK12.VK_ATTACHMENT_LOAD_OP_DONT_CARE)
                    .stencilStoreOp(VK12.VK_ATTACHMENT_STORE_OP_DONT_CARE)
                    .initialLayout(VK12.VK_IMAGE_LAYOUT_UNDEFINED)
                    .finalLayout(KHRSwapchain.VK_IMAGE_LAYOUT_PRESENT_SRC_KHR);

            // Depth attachment
            attachments.get(1)
                    .format(depthFormat)
                    .samples(VK12.VK_SAMPLE_COUNT_1_BIT)
                    .loadOp(VK12.VK_ATTACHMENT_LOAD_OP_CLEAR)
                    .storeOp(VK12.VK_ATTACHMENT_STORE_OP_DONT_CARE)
                    .stencilLoadOp(VK12.VK_ATTACHMENT_LOAD_OP_DONT_CARE)
                    .stencilStoreOp(VK12.VK_ATTACHMENT_STORE_OP_DONT_CARE)
                    .initialLayout(VK12.VK_IMAGE_LAYOUT_UNDEFINED)
                    .finalLayout(VK12.VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);

            // Subpass
            VkAttachmentReference.Buffer colorRef = VkAttachmentReference.calloc(1, stack)
                    .attachment(0)
                    .layout(VK12.VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);

            VkAttachmentReference depthRef = VkAttachmentReference.calloc(stack)
                    .attachment(1)
                    .layout(VK12.VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);

            VkSubpassDescription.Buffer subpass = VkSubpassDescription.calloc(1, stack)
                    .pipelineBindPoint(VK12.VK_PIPELINE_BIND_POINT_GRAPHICS)
                    .colorAttachmentCount(1)
                    .pColorAttachments(colorRef)
                    .pDepthStencilAttachment(depthRef);

            // Subpass dependency
            VkSubpassDependency.Buffer dependency = VkSubpassDependency.calloc(1, stack)
                    .srcSubpass(VK12.VK_SUBPASS_EXTERNAL)
                    .dstSubpass(0)
                    .srcStageMask(VK12.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT |
                            VK12.VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT)
                    .srcAccessMask(0)
                    .dstStageMask(VK12.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT |
                            VK12.VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT)
                    .dstAccessMask(VK12.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT |
                            VK12.VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT);

            // Create render pass
            VkRenderPassCreateInfo renderPassInfo = VkRenderPassCreateInfo.calloc(stack)
                    .sType(VK12.VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO)
                    .pAttachments(attachments)
                    .pSubpasses(subpass)
                    .pDependencies(dependency);

            LongBuffer pRenderPass = stack.mallocLong(1);
            vkCheck(VK12.vkCreateRenderPass(vulkanDevice.getDevice(), renderPassInfo, null, pRenderPass),
                    "vkCreateRenderPass");
            renderPass = pRenderPass.get(0);
        }
    }

    public void destroy() {
        if (renderPass != VK12.VK_NULL_HANDLE) {
            VK12.vkDestroyRenderPass(vulkanDevice.getDevice(), renderPass, null);
            renderPass = VK12.VK_NULL_HANDLE;
        }
    }

    public long getRenderPass() { return renderPass; }
}
