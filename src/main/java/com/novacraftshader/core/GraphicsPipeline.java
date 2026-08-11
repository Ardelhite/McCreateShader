package com.novacraftshader.core;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK13;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkGraphicsPipelineCreateInfo;
import org.lwjgl.vulkan.VkPipelineColorBlendAttachmentState;
import org.lwjgl.vulkan.VkPipelineColorBlendStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineDepthStencilStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineInputAssemblyStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkPipelineMultisampleStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineRasterizationStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineRenderingCreateInfo;
import org.lwjgl.vulkan.VkPipelineShaderStageCreateInfo;
import org.lwjgl.vulkan.VkPipelineVertexInputStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineViewportStateCreateInfo;
import org.lwjgl.vulkan.VkRect2D;
import org.lwjgl.vulkan.VkVertexInputAttributeDescription;
import org.lwjgl.vulkan.VkVertexInputBindingDescription;
import org.lwjgl.vulkan.VkViewport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.LongBuffer;

/**
 * A graphics pipeline for drawing coloured triangles with a depth test.
 *
 * <p>Deliberately narrow. Phase 3 is about proving the graphics path works at
 * all -- attachments, depth ordering, presentation -- not about a general
 * pipeline builder. A vertex position, a vertex colour and a depth test are
 * enough to tell a working renderer from a broken one, and everything beyond
 * that is speculation until there is real geometry to draw.
 *
 * <p>Built against either a render pass or a set of attachment formats,
 * matching whichever way {@link RenderTarget} was created.
 */
public final class GraphicsPipeline implements AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(GraphicsPipeline.class);

    /** Vertex layout: three floats of position, then three of colour. */
    public static final int VERTEX_STRIDE = 6 * Float.BYTES;

    private final LogicalDevice device;
    private final long layout;
    private final long pipeline;
    private final long vertexModule;
    private final long fragmentModule;

    private GraphicsPipeline(LogicalDevice device, long layout, long pipeline,
                             long vertexModule, long fragmentModule) {
        this.device = device;
        this.layout = layout;
        this.pipeline = pipeline;
        this.vertexModule = vertexModule;
        this.fragmentModule = fragmentModule;
    }

    /**
     * Build a pipeline.
     *
     * @param target        what it will draw into; supplies the render pass or
     *                      the attachment formats
     * @param vertexModule  compiled vertex shader; this takes ownership
     * @param fragmentModule compiled fragment shader; this takes ownership
     * @param pipelineCache a VkPipelineCache, or VK_NULL_HANDLE
     * @return the pipeline, or null if it could not be built
     */
    public static GraphicsPipeline create(LogicalDevice device, RenderTarget target,
                                          long vertexModule, long fragmentModule,
                                          long pipelineCache) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPipelineLayoutCreateInfo layoutInfo = VkPipelineLayoutCreateInfo.calloc(stack)
                    .sType(VK10.VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO);

            LongBuffer handle = stack.mallocLong(1);
            int result = VK10.vkCreatePipelineLayout(device.device(), layoutInfo, null, handle);
            if (result != VK10.VK_SUCCESS) {
                LOGGER.error("vkCreatePipelineLayout failed: {}",
                        VulkanResult.describe(result));
                destroyModules(device, vertexModule, fragmentModule);
                return null;
            }
            long layout = handle.get(0);

            VkPipelineShaderStageCreateInfo.Buffer stages =
                    VkPipelineShaderStageCreateInfo.calloc(2, stack);
            stages.get(0)
                    .sType(VK10.VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO)
                    .stage(VK10.VK_SHADER_STAGE_VERTEX_BIT)
                    .module(vertexModule)
                    .pName(stack.UTF8("main"));
            stages.get(1)
                    .sType(VK10.VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO)
                    .stage(VK10.VK_SHADER_STAGE_FRAGMENT_BIT)
                    .module(fragmentModule)
                    .pName(stack.UTF8("main"));

            VkVertexInputBindingDescription.Buffer binding =
                    VkVertexInputBindingDescription.calloc(1, stack);
            binding.get(0)
                    .binding(0)
                    .stride(VERTEX_STRIDE)
                    .inputRate(VK10.VK_VERTEX_INPUT_RATE_VERTEX);

            VkVertexInputAttributeDescription.Buffer attributes =
                    VkVertexInputAttributeDescription.calloc(2, stack);
            attributes.get(0)
                    .location(0)
                    .binding(0)
                    .format(VK10.VK_FORMAT_R32G32B32_SFLOAT)
                    .offset(0);
            attributes.get(1)
                    .location(1)
                    .binding(0)
                    .format(VK10.VK_FORMAT_R32G32B32_SFLOAT)
                    .offset(3 * Float.BYTES);

            VkPipelineVertexInputStateCreateInfo vertexInput =
                    VkPipelineVertexInputStateCreateInfo.calloc(stack)
                            .sType(VK10.VK_STRUCTURE_TYPE_PIPELINE_VERTEX_INPUT_STATE_CREATE_INFO)
                            .pVertexBindingDescriptions(binding)
                            .pVertexAttributeDescriptions(attributes);

            VkPipelineInputAssemblyStateCreateInfo inputAssembly =
                    VkPipelineInputAssemblyStateCreateInfo.calloc(stack)
                            .sType(VK10.VK_STRUCTURE_TYPE_PIPELINE_INPUT_ASSEMBLY_STATE_CREATE_INFO)
                            .topology(VK10.VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST);

            // Fixed viewport rather than dynamic state: the target does not
            // resize, and a baked viewport is one less thing to get wrong.
            VkViewport.Buffer viewport = VkViewport.calloc(1, stack);
            viewport.get(0)
                    .x(0).y(0)
                    .width(target.width()).height(target.height())
                    .minDepth(0.0f).maxDepth(1.0f);

            VkRect2D.Buffer scissor = VkRect2D.calloc(1, stack);
            scissor.get(0).offset().set(0, 0);
            scissor.get(0).extent().set(target.width(), target.height());

            VkPipelineViewportStateCreateInfo viewportState =
                    VkPipelineViewportStateCreateInfo.calloc(stack)
                            .sType(VK10.VK_STRUCTURE_TYPE_PIPELINE_VIEWPORT_STATE_CREATE_INFO)
                            .pViewports(viewport)
                            .pScissors(scissor);

            VkPipelineRasterizationStateCreateInfo rasterization =
                    VkPipelineRasterizationStateCreateInfo.calloc(stack)
                            .sType(VK10.VK_STRUCTURE_TYPE_PIPELINE_RASTERIZATION_STATE_CREATE_INFO)
                            .polygonMode(VK10.VK_POLYGON_MODE_FILL)
                            // No culling. Winding order is one more thing that
                            // could silently produce an empty image, and the
                            // test scene has nothing to gain from culling.
                            .cullMode(VK10.VK_CULL_MODE_NONE)
                            .frontFace(VK10.VK_FRONT_FACE_COUNTER_CLOCKWISE)
                            .lineWidth(1.0f);

            VkPipelineMultisampleStateCreateInfo multisample =
                    VkPipelineMultisampleStateCreateInfo.calloc(stack)
                            .sType(VK10.VK_STRUCTURE_TYPE_PIPELINE_MULTISAMPLE_STATE_CREATE_INFO)
                            .rasterizationSamples(VK10.VK_SAMPLE_COUNT_1_BIT);

            VkPipelineDepthStencilStateCreateInfo depthStencil =
                    VkPipelineDepthStencilStateCreateInfo.calloc(stack)
                            .sType(VK10.VK_STRUCTURE_TYPE_PIPELINE_DEPTH_STENCIL_STATE_CREATE_INFO)
                            .depthTestEnable(true)
                            .depthWriteEnable(true)
                            .depthCompareOp(VK10.VK_COMPARE_OP_LESS);

            // Blending off, so a sampled pixel is exactly the colour the shader
            // wrote and can be compared against an expected value.
            VkPipelineColorBlendAttachmentState.Buffer blendAttachment =
                    VkPipelineColorBlendAttachmentState.calloc(1, stack);
            blendAttachment.get(0)
                    .blendEnable(false)
                    .colorWriteMask(VK10.VK_COLOR_COMPONENT_R_BIT
                            | VK10.VK_COLOR_COMPONENT_G_BIT
                            | VK10.VK_COLOR_COMPONENT_B_BIT
                            | VK10.VK_COLOR_COMPONENT_A_BIT);

            VkPipelineColorBlendStateCreateInfo colorBlend =
                    VkPipelineColorBlendStateCreateInfo.calloc(stack)
                            .sType(VK10.VK_STRUCTURE_TYPE_PIPELINE_COLOR_BLEND_STATE_CREATE_INFO)
                            .pAttachments(blendAttachment);

            VkGraphicsPipelineCreateInfo.Buffer pipelineInfo =
                    VkGraphicsPipelineCreateInfo.calloc(1, stack);
            pipelineInfo.get(0)
                    .sType(VK10.VK_STRUCTURE_TYPE_GRAPHICS_PIPELINE_CREATE_INFO)
                    .pStages(stages)
                    .pVertexInputState(vertexInput)
                    .pInputAssemblyState(inputAssembly)
                    .pViewportState(viewportState)
                    .pRasterizationState(rasterization)
                    .pMultisampleState(multisample)
                    .pDepthStencilState(depthStencil)
                    .pColorBlendState(colorBlend)
                    .layout(layout)
                    .renderPass(target.renderPass())
                    .subpass(0);

            if (target.mode() == RenderTarget.Mode.DYNAMIC_RENDERING) {
                // With no render pass to describe them, the attachment formats
                // are given to the pipeline directly.
                VkPipelineRenderingCreateInfo renderingInfo =
                        VkPipelineRenderingCreateInfo.calloc(stack)
                                .sType(VK13.VK_STRUCTURE_TYPE_PIPELINE_RENDERING_CREATE_INFO)
                                .pColorAttachmentFormats(
                                        stack.ints(target.color().format()))
                                .depthAttachmentFormat(target.depth().format());
                pipelineInfo.get(0).pNext(renderingInfo.address());
            }

            result = VK10.vkCreateGraphicsPipelines(
                    device.device(), pipelineCache, pipelineInfo, null, handle);
            if (result != VK10.VK_SUCCESS) {
                LOGGER.error("vkCreateGraphicsPipelines failed: {}",
                        VulkanResult.describe(result));
                VK10.vkDestroyPipelineLayout(device.device(), layout, null);
                destroyModules(device, vertexModule, fragmentModule);
                return null;
            }

            return new GraphicsPipeline(device, layout, handle.get(0),
                    vertexModule, fragmentModule);
        }
    }

    /** Bind the pipeline and draw from a vertex buffer. */
    public void draw(VkCommandBuffer commandBuffer, GpuBuffer vertices, int vertexCount) {
        VK10.vkCmdBindPipeline(commandBuffer, VK10.VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VK10.vkCmdBindVertexBuffers(commandBuffer, 0,
                    stack.longs(vertices.handle()), stack.longs(0));
        }

        VK10.vkCmdDraw(commandBuffer, vertexCount, 1, 0, 0);
    }

    @Override
    public void close() {
        if (pipeline != VK10.VK_NULL_HANDLE) {
            VK10.vkDestroyPipeline(device.device(), pipeline, null);
        }
        if (layout != VK10.VK_NULL_HANDLE) {
            VK10.vkDestroyPipelineLayout(device.device(), layout, null);
        }
        destroyModules(device, vertexModule, fragmentModule);
    }

    private static void destroyModules(LogicalDevice device, long vertex, long fragment) {
        if (vertex != VK10.VK_NULL_HANDLE) {
            VK10.vkDestroyShaderModule(device.device(), vertex, null);
        }
        if (fragment != VK10.VK_NULL_HANDLE) {
            VK10.vkDestroyShaderModule(device.device(), fragment, null);
        }
    }
}
