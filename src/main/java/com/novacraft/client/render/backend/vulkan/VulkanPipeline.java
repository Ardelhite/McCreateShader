package com.novacraft.client.render.backend.vulkan;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.LongBuffer;

import static com.novacraft.client.render.backend.vulkan.VulkanUtil.vkCheck;

/**
 * Manages Vulkan graphics pipeline creation.
 */
public final class VulkanPipeline {

    private final VulkanDevice vulkanDevice;

    private long pipeline = VK12.VK_NULL_HANDLE;
    private long pipelineLayout = VK12.VK_NULL_HANDLE;

    public VulkanPipeline(VulkanDevice vulkanDevice) {
        this.vulkanDevice = vulkanDevice;
    }

    /**
     * Create a graphics pipeline for terrain rendering.
     * @param vertModule vertex shader module
     * @param fragModule fragment shader module
     * @param renderPass the render pass
     * @param descriptorSetLayout descriptor set layout (or VK_NULL_HANDLE)
     * @param extent_width viewport width
     * @param extent_height viewport height
     */
    public void create(long vertModule, long fragModule, long renderPass,
                       long descriptorSetLayout, int extent_width, int extent_height) {
        VkDevice device = vulkanDevice.getDevice();

        try (MemoryStack stack = MemoryStack.stackPush()) {
            // Shader stages
            VkPipelineShaderStageCreateInfo.Buffer shaderStages =
                    VkPipelineShaderStageCreateInfo.calloc(2, stack);

            shaderStages.get(0)
                    .sType(VK12.VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO)
                    .stage(VK12.VK_SHADER_STAGE_VERTEX_BIT)
                    .module(vertModule)
                    .pName(stack.UTF8("main"));

            shaderStages.get(1)
                    .sType(VK12.VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO)
                    .stage(VK12.VK_SHADER_STAGE_FRAGMENT_BIT)
                    .module(fragModule)
                    .pName(stack.UTF8("main"));

            // Vertex input: terrain compact format (20 bytes)
            VkVertexInputBindingDescription.Buffer bindingDesc =
                    VkVertexInputBindingDescription.calloc(1, stack)
                            .binding(0)
                            .stride(20) // CompactVertexFormat stride
                            .inputRate(VK12.VK_VERTEX_INPUT_RATE_VERTEX);

            VkVertexInputAttributeDescription.Buffer attrDescs =
                    VkVertexInputAttributeDescription.calloc(5, stack);

            // Position: 3x int16 at offset 0
            attrDescs.get(0).binding(0).location(0)
                    .format(VK12.VK_FORMAT_R16G16B16_SNORM).offset(0);
            // Color: 4x uint8 at offset 6
            attrDescs.get(1).binding(0).location(1)
                    .format(VK12.VK_FORMAT_R8G8B8A8_UNORM).offset(6);
            // UV: 2x uint16 at offset 10
            attrDescs.get(2).binding(0).location(2)
                    .format(VK12.VK_FORMAT_R16G16_UNORM).offset(10);
            // Lightmap: 2x uint8 at offset 14
            attrDescs.get(3).binding(0).location(3)
                    .format(VK12.VK_FORMAT_R8G8_UINT).offset(14);
            // Normal: packed 10-10-10-2 at offset 16
            attrDescs.get(4).binding(0).location(4)
                    .format(VK12.VK_FORMAT_A2B10G10R10_SNORM_PACK32).offset(16);

            VkPipelineVertexInputStateCreateInfo vertexInputInfo =
                    VkPipelineVertexInputStateCreateInfo.calloc(stack)
                            .sType(VK12.VK_STRUCTURE_TYPE_PIPELINE_VERTEX_INPUT_STATE_CREATE_INFO)
                            .pVertexBindingDescriptions(bindingDesc)
                            .pVertexAttributeDescriptions(attrDescs);

            // Input assembly
            VkPipelineInputAssemblyStateCreateInfo inputAssembly =
                    VkPipelineInputAssemblyStateCreateInfo.calloc(stack)
                            .sType(VK12.VK_STRUCTURE_TYPE_PIPELINE_INPUT_ASSEMBLY_STATE_CREATE_INFO)
                            .topology(VK12.VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST)
                            .primitiveRestartEnable(false);

            // Viewport and scissor (dynamic state)
            VkViewport.Buffer viewport = VkViewport.calloc(1, stack)
                    .x(0).y(0)
                    .width(extent_width).height(extent_height)
                    .minDepth(0.0f).maxDepth(1.0f);

            VkRect2D.Buffer scissor = VkRect2D.calloc(1, stack);
            scissor.offset().x(0).y(0);
            scissor.extent().width(extent_width).height(extent_height);

            VkPipelineViewportStateCreateInfo viewportState =
                    VkPipelineViewportStateCreateInfo.calloc(stack)
                            .sType(VK12.VK_STRUCTURE_TYPE_PIPELINE_VIEWPORT_STATE_CREATE_INFO)
                            .pViewports(viewport)
                            .pScissors(scissor);

            // Rasterization
            VkPipelineRasterizationStateCreateInfo rasterizer =
                    VkPipelineRasterizationStateCreateInfo.calloc(stack)
                            .sType(VK12.VK_STRUCTURE_TYPE_PIPELINE_RASTERIZATION_STATE_CREATE_INFO)
                            .depthClampEnable(false)
                            .rasterizerDiscardEnable(false)
                            .polygonMode(VK12.VK_POLYGON_MODE_FILL)
                            .lineWidth(1.0f)
                            .cullMode(VK12.VK_CULL_MODE_BACK_BIT)
                            .frontFace(VK12.VK_FRONT_FACE_COUNTER_CLOCKWISE)
                            .depthBiasEnable(false);

            // Multisampling (disabled)
            VkPipelineMultisampleStateCreateInfo multisampling =
                    VkPipelineMultisampleStateCreateInfo.calloc(stack)
                            .sType(VK12.VK_STRUCTURE_TYPE_PIPELINE_MULTISAMPLE_STATE_CREATE_INFO)
                            .sampleShadingEnable(false)
                            .rasterizationSamples(VK12.VK_SAMPLE_COUNT_1_BIT);

            // Depth stencil
            VkPipelineDepthStencilStateCreateInfo depthStencil =
                    VkPipelineDepthStencilStateCreateInfo.calloc(stack)
                            .sType(VK12.VK_STRUCTURE_TYPE_PIPELINE_DEPTH_STENCIL_STATE_CREATE_INFO)
                            .depthTestEnable(true)
                            .depthWriteEnable(true)
                            .depthCompareOp(VK12.VK_COMPARE_OP_LESS_OR_EQUAL)
                            .depthBoundsTestEnable(false)
                            .stencilTestEnable(false);

            // Color blending
            VkPipelineColorBlendAttachmentState.Buffer colorBlendAttachment =
                    VkPipelineColorBlendAttachmentState.calloc(1, stack)
                            .colorWriteMask(VK12.VK_COLOR_COMPONENT_R_BIT |
                                    VK12.VK_COLOR_COMPONENT_G_BIT |
                                    VK12.VK_COLOR_COMPONENT_B_BIT |
                                    VK12.VK_COLOR_COMPONENT_A_BIT)
                            .blendEnable(false);

            VkPipelineColorBlendStateCreateInfo colorBlending =
                    VkPipelineColorBlendStateCreateInfo.calloc(stack)
                            .sType(VK12.VK_STRUCTURE_TYPE_PIPELINE_COLOR_BLEND_STATE_CREATE_INFO)
                            .logicOpEnable(false)
                            .pAttachments(colorBlendAttachment);

            // Dynamic state
            VkPipelineDynamicStateCreateInfo dynamicState =
                    VkPipelineDynamicStateCreateInfo.calloc(stack)
                            .sType(VK12.VK_STRUCTURE_TYPE_PIPELINE_DYNAMIC_STATE_CREATE_INFO)
                            .pDynamicStates(stack.ints(
                                    VK12.VK_DYNAMIC_STATE_VIEWPORT,
                                    VK12.VK_DYNAMIC_STATE_SCISSOR));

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

            // Create graphics pipeline
            VkGraphicsPipelineCreateInfo.Buffer pipelineInfo =
                    VkGraphicsPipelineCreateInfo.calloc(1, stack)
                            .sType(VK12.VK_STRUCTURE_TYPE_GRAPHICS_PIPELINE_CREATE_INFO)
                            .pStages(shaderStages)
                            .pVertexInputState(vertexInputInfo)
                            .pInputAssemblyState(inputAssembly)
                            .pViewportState(viewportState)
                            .pRasterizationState(rasterizer)
                            .pMultisampleState(multisampling)
                            .pDepthStencilState(depthStencil)
                            .pColorBlendState(colorBlending)
                            .pDynamicState(dynamicState)
                            .layout(pipelineLayout)
                            .renderPass(renderPass)
                            .subpass(0);

            LongBuffer pPipeline = stack.mallocLong(1);
            vkCheck(VK12.vkCreateGraphicsPipelines(device, VK12.VK_NULL_HANDLE, pipelineInfo, null, pPipeline),
                    "vkCreateGraphicsPipelines");
            pipeline = pPipeline.get(0);
        }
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
