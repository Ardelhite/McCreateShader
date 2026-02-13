package com.novacraft.client.render.backend.vulkan;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.LongBuffer;

import static com.novacraft.client.render.backend.vulkan.VulkanUtil.vkCheck;

/**
 * Manages Vulkan compute pipeline creation and dispatch.
 */
public final class VulkanComputePipeline {

    private final VulkanDevice vulkanDevice;

    private long pipeline = VK12.VK_NULL_HANDLE;
    private long pipelineLayout = VK12.VK_NULL_HANDLE;

    public VulkanComputePipeline(VulkanDevice vulkanDevice) {
        this.vulkanDevice = vulkanDevice;
    }

    /**
     * Create a compute pipeline.
     * @param computeModule compiled compute shader module
     * @param descriptorSetLayout descriptor set layout for compute inputs/outputs
     */
    public void create(long computeModule, long descriptorSetLayout) {
        VkDevice device = vulkanDevice.getDevice();

        try (MemoryStack stack = MemoryStack.stackPush()) {
            // Pipeline layout
            VkPipelineLayoutCreateInfo layoutInfo = VkPipelineLayoutCreateInfo.calloc(stack)
                    .sType(VK12.VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO);

            if (descriptorSetLayout != VK12.VK_NULL_HANDLE) {
                layoutInfo.pSetLayouts(stack.longs(descriptorSetLayout));
            }

            LongBuffer pLayout = stack.mallocLong(1);
            vkCheck(VK12.vkCreatePipelineLayout(device, layoutInfo, null, pLayout),
                    "vkCreatePipelineLayout");
            pipelineLayout = pLayout.get(0);

            // Compute pipeline
            VkComputePipelineCreateInfo.Buffer pipelineInfo =
                    VkComputePipelineCreateInfo.calloc(1, stack)
                            .sType(VK12.VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO)
                            .layout(pipelineLayout);

            pipelineInfo.stage()
                    .sType(VK12.VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO)
                    .stage(VK12.VK_SHADER_STAGE_COMPUTE_BIT)
                    .module(computeModule)
                    .pName(stack.UTF8("main"));

            LongBuffer pPipeline = stack.mallocLong(1);
            vkCheck(VK12.vkCreateComputePipelines(device, VK12.VK_NULL_HANDLE, pipelineInfo, null, pPipeline),
                    "vkCreateComputePipelines");
            pipeline = pPipeline.get(0);
        }
    }

    /**
     * Record compute dispatch commands.
     */
    public void dispatch(VkCommandBuffer commandBuffer, int groupsX, int groupsY, int groupsZ) {
        VK12.vkCmdBindPipeline(commandBuffer, VK12.VK_PIPELINE_BIND_POINT_COMPUTE, pipeline);
        VK12.vkCmdDispatch(commandBuffer, groupsX, groupsY, groupsZ);
    }

    public void destroy() {
        VkDevice device = vulkanDevice.getDevice();
        if (pipeline != VK12.VK_NULL_HANDLE) {
            VK12.vkDestroyPipeline(device, pipeline, null);
            pipeline = VK12.VK_NULL_HANDLE;
        }
        if (pipelineLayout != VK12.VK_NULL_HANDLE) {
            VK12.vkDestroyPipelineLayout(device, pipelineLayout, null);
            pipelineLayout = VK12.VK_NULL_HANDLE;
        }
    }

    public long getPipeline() { return pipeline; }
    public long getPipelineLayout() { return pipelineLayout; }
}
