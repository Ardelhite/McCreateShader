package com.novacraftshader.core;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.shaderc.Shaderc;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK13;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.lwjgl.vulkan.VkDescriptorSetAllocateInfo;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;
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
import org.lwjgl.vulkan.VkPushConstantRange;
import org.lwjgl.vulkan.VkRect2D;
import org.lwjgl.vulkan.VkSamplerCreateInfo;
import org.lwjgl.vulkan.VkVertexInputAttributeDescription;
import org.lwjgl.vulkan.VkVertexInputBindingDescription;
import org.lwjgl.vulkan.VkViewport;
import org.lwjgl.vulkan.VkWriteDescriptorSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;

/**
 * Draws Sodium's compact chunk meshes from the mirrored region arenas.
 *
 * <p>The vertex shader is a port of Sodium 0.8's own decode
 * ({@code chunk_vertex.glsl}): positions arrive as two u32 words carrying
 * three 20-bit coordinates interleaved 10 bits at a time, scaled by
 * {@code 32 / 2^20} around a -8 origin; texture coordinates are 15-bit
 * normalized with a sign bit of bias (the bias shrink is skipped here); the
 * fourth attribute packs the lightmap coordinates, material and -- crucially
 * -- the <em>draw id</em>, from which each vertex derives its section's
 * translation inside the region. One push constant per region batch therefore
 * covers every section in it.
 *
 * <p>The lightmap is the same approximation the other mirror pipelines use;
 * Sodium samples the real lightmap texture, which is a known remaining delta.
 */
public final class SodiumChunkPipeline implements AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(SodiumChunkPipeline.class);

    /** CompactChunkVertex.STRIDE. */
    public static final int VERTEX_STRIDE = 20;

    /** mat4 MVP + region offset + fog colour + fog params. */
    public static final int PUSH_CONSTANT_BYTES = 112;

    private static final String VERTEX_SHADER = """
            #version 450

            layout(push_constant) uniform PushData {
                mat4 mvp;
                vec4 regionOffset;
                vec4 fogColor;
                vec4 fogParams; // start, end, shape, unused
            } push;

            layout(binding = 1) uniform sampler2D lightmapSampler;

            layout(location = 0) in uvec2 inPosition;
            layout(location = 1) in vec4 inColor;
            layout(location = 2) in uvec2 inTexCoord;
            layout(location = 3) in uvec4 inLightAndData;

            layout(location = 0) out vec4 fragColor;
            layout(location = 1) out vec2 fragUv;
            layout(location = 2) out float fogFactor;

            void main() {
                // Sodium's 20-bit interleaved position decode.
                uvec3 hi = (uvec3(inPosition.x) >> uvec3(0u, 10u, 20u)) & uvec3(0x3FFu);
                uvec3 lo = (uvec3(inPosition.y) >> uvec3(0u, 10u, 20u)) & uvec3(0x3FFu);
                vec3 local = vec3((hi << 10u) | lo) * (32.0 / 1048576.0) - 8.0;

                // The draw id names the section's slot in the 8x4x8 region.
                uint drawId = inLightAndData.w;
                vec3 section = vec3((uvec3(drawId) >> uvec3(5u, 0u, 2u))
                        & uvec3(7u, 3u, 7u)) * 16.0;

                vec3 position = local + section + push.regionOffset.xyz;
                gl_Position = push.mvp * vec4(position, 1.0);

                // Sodium samples the real lightmap in the vertex stage too.
                vec2 lightCoord = vec2(inLightAndData.xy) / 256.0;
                vec3 light = texture(lightmapSampler, lightCoord).rgb;
                fragColor = vec4(inColor.rgb * light, inColor.a);
                fragUv = vec2(inTexCoord & uvec2(0x7FFFu)) / 32768.0;

                float dist = push.fogParams.z > 0.5
                        ? max(length(position.xz), abs(position.y))
                        : length(position);
                fogFactor = clamp((push.fogParams.y - dist)
                        / (push.fogParams.y - push.fogParams.x), 0.0, 1.0);
            }
            """;

    private static final String FRAGMENT_SHADER = """
            #version 450

            layout(push_constant) uniform PushData {
                mat4 mvp;
                vec4 regionOffset;
                vec4 fogColor;
                vec4 fogParams;
            } push;

            layout(binding = 0) uniform sampler2D atlasSampler;

            layout(location = 0) in vec4 fragColor;
            layout(location = 1) in vec2 fragUv;
            layout(location = 2) in float fogFactor;

            layout(location = 0) out vec4 outColor;

            void main() {
                vec4 texel = texture(atlasSampler, fragUv);
                // Sodium's cutout passes rely on fragment discard.
                if (texel.a < 0.1) {
                    discard;
                }
                vec4 color = texel * fragColor;
                outColor = vec4(mix(push.fogColor.rgb, color.rgb, fogFactor),
                        color.a);
            }
            """;

    private final LogicalDevice device;
    private final long descriptorSetLayout;
    private final long descriptorPool;
    private final long descriptorSet;
    private final long sampler;
    private final long lightmapSampler;
    private final long layout;
    private final long pipeline;

    private SodiumChunkPipeline(LogicalDevice device, long descriptorSetLayout,
                                long descriptorPool, long descriptorSet, long sampler,
                                long lightmapSampler, long layout, long pipeline) {
        this.device = device;
        this.descriptorSetLayout = descriptorSetLayout;
        this.descriptorPool = descriptorPool;
        this.descriptorSet = descriptorSet;
        this.sampler = sampler;
        this.lightmapSampler = lightmapSampler;
        this.layout = layout;
        this.pipeline = pipeline;
    }

    public static SodiumChunkPipeline create(VulkanContext context, LogicalDevice device,
                                             RenderTarget target, long pipelineCache) {
        return create(context, device, target, pipelineCache, false);
    }

    /**
     * @param translucent vanilla translucent-pass state: blending on, depth
     *                    writes off (test stays on)
     */
    public static SodiumChunkPipeline create(VulkanContext context, LogicalDevice device,
                                             RenderTarget target, long pipelineCache,
                                             boolean translucent) {
        ShaderCompiler compiler = context.shaderCompiler();
        if (compiler == null) {
            return null;
        }
        long vertexModule = compileModule(compiler, device, VERTEX_SHADER,
                Shaderc.shaderc_vertex_shader, "sodium-chunk.vert");
        long fragmentModule = compileModule(compiler, device, FRAGMENT_SHADER,
                Shaderc.shaderc_fragment_shader, "sodium-chunk.frag");
        if (vertexModule == VK10.VK_NULL_HANDLE || fragmentModule == VK10.VK_NULL_HANDLE) {
            destroyModules(device, vertexModule, fragmentModule);
            return null;
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorSetLayoutBinding.Buffer bindings =
                    VkDescriptorSetLayoutBinding.calloc(2, stack);
            bindings.get(0).binding(0)
                    .descriptorType(VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(1)
                    .stageFlags(VK10.VK_SHADER_STAGE_FRAGMENT_BIT);
            // The lightmap, sampled in the vertex stage the way vanilla's
            // terrain and entity shaders do.
            bindings.get(1).binding(1)
                    .descriptorType(VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(1)
                    .stageFlags(VK10.VK_SHADER_STAGE_VERTEX_BIT
                            | VK10.VK_SHADER_STAGE_FRAGMENT_BIT);
            VkDescriptorSetLayoutCreateInfo setLayoutInfo =
                    VkDescriptorSetLayoutCreateInfo.calloc(stack)
                            .sType(VK10.VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO)
                            .pBindings(bindings);
            LongBuffer handle = stack.mallocLong(1);
            if (VK10.vkCreateDescriptorSetLayout(device.device(), setLayoutInfo, null,
                    handle) != VK10.VK_SUCCESS) {
                destroyModules(device, vertexModule, fragmentModule);
                return null;
            }
            long descriptorSetLayout = handle.get(0);

            VkDescriptorPoolSize.Buffer poolSizes = VkDescriptorPoolSize.calloc(1, stack);
            poolSizes.get(0).type(VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(2);
            VkDescriptorPoolCreateInfo poolInfo = VkDescriptorPoolCreateInfo.calloc(stack)
                    .sType(VK10.VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO)
                    .maxSets(1)
                    .pPoolSizes(poolSizes);
            if (VK10.vkCreateDescriptorPool(device.device(), poolInfo, null, handle)
                    != VK10.VK_SUCCESS) {
                cleanup(device, descriptorSetLayout, 0, 0, 0);
                destroyModules(device, vertexModule, fragmentModule);
                return null;
            }
            long descriptorPool = handle.get(0);

            VkDescriptorSetAllocateInfo allocateInfo = VkDescriptorSetAllocateInfo.calloc(stack)
                    .sType(VK10.VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO)
                    .descriptorPool(descriptorPool)
                    .pSetLayouts(stack.longs(descriptorSetLayout));
            if (VK10.vkAllocateDescriptorSets(device.device(), allocateInfo, handle)
                    != VK10.VK_SUCCESS) {
                cleanup(device, descriptorSetLayout, descriptorPool, 0, 0);
                destroyModules(device, vertexModule, fragmentModule);
                return null;
            }
            long descriptorSet = handle.get(0);

            VkSamplerCreateInfo samplerInfo = VkSamplerCreateInfo.calloc(stack)
                    .sType(VK10.VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO)
                    .magFilter(VK10.VK_FILTER_NEAREST)
                    .minFilter(VK10.VK_FILTER_NEAREST)
                    .mipmapMode(VK10.VK_SAMPLER_MIPMAP_MODE_NEAREST)
                    .addressModeU(VK10.VK_SAMPLER_ADDRESS_MODE_REPEAT)
                    .addressModeV(VK10.VK_SAMPLER_ADDRESS_MODE_REPEAT)
                    .addressModeW(VK10.VK_SAMPLER_ADDRESS_MODE_REPEAT);
            if (VK10.vkCreateSampler(device.device(), samplerInfo, null, handle)
                    != VK10.VK_SUCCESS) {
                cleanup(device, descriptorSetLayout, descriptorPool, 0, 0);
                destroyModules(device, vertexModule, fragmentModule);
                return null;
            }
            long sampler = handle.get(0);

            samplerInfo.magFilter(VK10.VK_FILTER_LINEAR)
                    .minFilter(VK10.VK_FILTER_LINEAR)
                    .addressModeU(VK10.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeV(VK10.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeW(VK10.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE);
            if (VK10.vkCreateSampler(device.device(), samplerInfo, null, handle)
                    != VK10.VK_SUCCESS) {
                VK10.vkDestroySampler(device.device(), sampler, null);
                cleanup(device, descriptorSetLayout, descriptorPool, 0, 0);
                destroyModules(device, vertexModule, fragmentModule);
                return null;
            }
            long lightmapSampler = handle.get(0);

            VkPushConstantRange.Buffer pushRange = VkPushConstantRange.calloc(1, stack);
            pushRange.get(0)
                    .stageFlags(VK10.VK_SHADER_STAGE_VERTEX_BIT
                            | VK10.VK_SHADER_STAGE_FRAGMENT_BIT)
                    .offset(0).size(PUSH_CONSTANT_BYTES);
            VkPipelineLayoutCreateInfo layoutInfo = VkPipelineLayoutCreateInfo.calloc(stack)
                    .sType(VK10.VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO)
                    .pSetLayouts(stack.longs(descriptorSetLayout))
                    .pPushConstantRanges(pushRange);
            if (VK10.vkCreatePipelineLayout(device.device(), layoutInfo, null, handle)
                    != VK10.VK_SUCCESS) {
                cleanup(device, descriptorSetLayout, descriptorPool, sampler, 0);
                destroyModules(device, vertexModule, fragmentModule);
                return null;
            }
            long layout = handle.get(0);

            long pipeline = createPipeline(device, target, pipelineCache, stack,
                    vertexModule, fragmentModule, layout, translucent);
            destroyModules(device, vertexModule, fragmentModule);
            if (pipeline == VK10.VK_NULL_HANDLE) {
                cleanup(device, descriptorSetLayout, descriptorPool, sampler, layout);
                return null;
            }
            return new SodiumChunkPipeline(device, descriptorSetLayout, descriptorPool,
                    descriptorSet, sampler, lightmapSampler, layout, pipeline);
        }
    }

    public void bindAtlas(GpuImage atlas, GpuImage lightmap) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorImageInfo.Buffer atlasInfo = VkDescriptorImageInfo.calloc(1, stack);
            atlasInfo.get(0).sampler(sampler).imageView(atlas.view())
                    .imageLayout(VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            VkDescriptorImageInfo.Buffer lightInfo = VkDescriptorImageInfo.calloc(1, stack);
            lightInfo.get(0).sampler(lightmapSampler).imageView(lightmap.view())
                    .imageLayout(VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(2, stack);
            writes.get(0).sType(VK10.VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                    .dstSet(descriptorSet).dstBinding(0)
                    .descriptorType(VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(1)
                    .pImageInfo(atlasInfo);
            writes.get(1).sType(VK10.VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                    .dstSet(descriptorSet).dstBinding(1)
                    .descriptorType(VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(1)
                    .pImageInfo(lightInfo);
            VK10.vkUpdateDescriptorSets(device.device(), writes, null);
        }
    }

    public void bind(VkCommandBuffer commandBuffer) {
        VK10.vkCmdBindPipeline(commandBuffer,
                VK10.VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VK10.vkCmdBindDescriptorSets(commandBuffer,
                    VK10.VK_PIPELINE_BIND_POINT_GRAPHICS, layout, 0,
                    stack.longs(descriptorSet), null);
        }
    }

    /** One region batch: bind its arena, push its constants, run its draws. */
    public void drawBatch(VkCommandBuffer commandBuffer, GpuBuffer arena,
                          GpuBuffer quadIndices, int[] indexCounts, int[] firstIndices,
                          int[] baseVertices, ByteBuffer pushConstants) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VK10.vkCmdBindVertexBuffers(commandBuffer, 0,
                    stack.longs(arena.handle()), stack.longs(0));
        }
        VK10.vkCmdPushConstants(commandBuffer, layout,
                VK10.VK_SHADER_STAGE_VERTEX_BIT | VK10.VK_SHADER_STAGE_FRAGMENT_BIT,
                0, pushConstants);
        VK10.vkCmdBindIndexBuffer(commandBuffer, quadIndices.handle(), 0,
                VK10.VK_INDEX_TYPE_UINT32);
        for (int i = 0; i < indexCounts.length; i++) {
            VK10.vkCmdDrawIndexed(commandBuffer, indexCounts[i], 1,
                    firstIndices[i], baseVertices[i], 0);
        }
    }

    @Override
    public void close() {
        if (pipeline != VK10.VK_NULL_HANDLE) {
            VK10.vkDestroyPipeline(device.device(), pipeline, null);
        }
        VK10.vkDestroySampler(device.device(), lightmapSampler, null);
        cleanup(device, descriptorSetLayout, descriptorPool, sampler, layout);
    }

    // ---- helpers ----

    private static long createPipeline(LogicalDevice device, RenderTarget target,
                                       long pipelineCache, MemoryStack stack,
                                       long vertexModule, long fragmentModule,
                                       long layout, boolean translucent) {
        VkPipelineShaderStageCreateInfo.Buffer stages =
                VkPipelineShaderStageCreateInfo.calloc(2, stack);
        stages.get(0).sType(VK10.VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO)
                .stage(VK10.VK_SHADER_STAGE_VERTEX_BIT)
                .module(vertexModule).pName(stack.UTF8("main"));
        stages.get(1).sType(VK10.VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO)
                .stage(VK10.VK_SHADER_STAGE_FRAGMENT_BIT)
                .module(fragmentModule).pName(stack.UTF8("main"));

        VkVertexInputBindingDescription.Buffer binding =
                VkVertexInputBindingDescription.calloc(1, stack);
        binding.get(0).binding(0).stride(VERTEX_STRIDE)
                .inputRate(VK10.VK_VERTEX_INPUT_RATE_VERTEX);

        // CompactChunkVertex: u32x2 position words, unorm8x4 colour, u16x2
        // texture, u8x4 light/material/draw-id.
        VkVertexInputAttributeDescription.Buffer attributes =
                VkVertexInputAttributeDescription.calloc(4, stack);
        attributes.get(0).location(0).binding(0)
                .format(VK10.VK_FORMAT_R32G32_UINT).offset(0);
        attributes.get(1).location(1).binding(0)
                .format(VK10.VK_FORMAT_R8G8B8A8_UNORM).offset(8);
        attributes.get(2).location(2).binding(0)
                .format(VK10.VK_FORMAT_R16G16_UINT).offset(12);
        attributes.get(3).location(3).binding(0)
                .format(VK10.VK_FORMAT_R8G8B8A8_UINT).offset(16);

        VkPipelineVertexInputStateCreateInfo vertexInput =
                VkPipelineVertexInputStateCreateInfo.calloc(stack)
                        .sType(VK10.VK_STRUCTURE_TYPE_PIPELINE_VERTEX_INPUT_STATE_CREATE_INFO)
                        .pVertexBindingDescriptions(binding)
                        .pVertexAttributeDescriptions(attributes);

        VkPipelineInputAssemblyStateCreateInfo inputAssembly =
                VkPipelineInputAssemblyStateCreateInfo.calloc(stack)
                        .sType(VK10.VK_STRUCTURE_TYPE_PIPELINE_INPUT_ASSEMBLY_STATE_CREATE_INFO)
                        .topology(VK10.VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST);

        VkViewport.Buffer viewport = VkViewport.calloc(1, stack);
        viewport.get(0).x(0).y(0)
                .width(target.width()).height(target.height())
                .minDepth(0.0f).maxDepth(1.0f);
        VkRect2D.Buffer scissor = VkRect2D.calloc(1, stack);
        scissor.get(0).offset().set(0, 0);
        scissor.get(0).extent().set(target.width(), target.height());
        VkPipelineViewportStateCreateInfo viewportState =
                VkPipelineViewportStateCreateInfo.calloc(stack)
                        .sType(VK10.VK_STRUCTURE_TYPE_PIPELINE_VIEWPORT_STATE_CREATE_INFO)
                        .pViewports(viewport).pScissors(scissor);

        VkPipelineRasterizationStateCreateInfo rasterization =
                VkPipelineRasterizationStateCreateInfo.calloc(stack)
                        .sType(VK10.VK_STRUCTURE_TYPE_PIPELINE_RASTERIZATION_STATE_CREATE_INFO)
                        .polygonMode(VK10.VK_POLYGON_MODE_FILL)
                        // Vanilla culls terrain back faces; without this the
                        // water surface's two-sided quads double-blend into
                        // near-opacity. Empirically the game's quads come out
                        // counter-clockwise in our clip space (the Y flip and
                        // the game's own winding cancel out).
                        .cullMode(VK10.VK_CULL_MODE_BACK_BIT)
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
                        .depthWriteEnable(!translucent)
                        .depthCompareOp(VK10.VK_COMPARE_OP_LESS);

        VkPipelineColorBlendAttachmentState.Buffer blendAttachment =
                VkPipelineColorBlendAttachmentState.calloc(1, stack);
        blendAttachment.get(0).blendEnable(translucent)
                .colorWriteMask(VK10.VK_COLOR_COMPONENT_R_BIT
                        | VK10.VK_COLOR_COMPONENT_G_BIT
                        | VK10.VK_COLOR_COMPONENT_B_BIT
                        | VK10.VK_COLOR_COMPONENT_A_BIT);
        if (translucent) {
            blendAttachment.get(0)
                    .srcColorBlendFactor(VK10.VK_BLEND_FACTOR_SRC_ALPHA)
                    .dstColorBlendFactor(VK10.VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA)
                    .colorBlendOp(VK10.VK_BLEND_OP_ADD)
                    .srcAlphaBlendFactor(VK10.VK_BLEND_FACTOR_ONE)
                    .dstAlphaBlendFactor(VK10.VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA)
                    .alphaBlendOp(VK10.VK_BLEND_OP_ADD);
        }
        VkPipelineColorBlendStateCreateInfo colorBlend =
                VkPipelineColorBlendStateCreateInfo.calloc(stack)
                        .sType(VK10.VK_STRUCTURE_TYPE_PIPELINE_COLOR_BLEND_STATE_CREATE_INFO)
                        .pAttachments(blendAttachment);

        VkGraphicsPipelineCreateInfo.Buffer pipelineInfo =
                VkGraphicsPipelineCreateInfo.calloc(1, stack);
        pipelineInfo.get(0).sType(VK10.VK_STRUCTURE_TYPE_GRAPHICS_PIPELINE_CREATE_INFO)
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
            VkPipelineRenderingCreateInfo renderingInfo =
                    VkPipelineRenderingCreateInfo.calloc(stack)
                            .sType(VK13.VK_STRUCTURE_TYPE_PIPELINE_RENDERING_CREATE_INFO)
                            .pColorAttachmentFormats(stack.ints(target.color().format()))
                            .depthAttachmentFormat(target.depth().format());
            pipelineInfo.get(0).pNext(renderingInfo.address());
        }

        LongBuffer handle = stack.mallocLong(1);
        int result = VK10.vkCreateGraphicsPipelines(
                device.device(), pipelineCache, pipelineInfo, null, handle);
        if (result != VK10.VK_SUCCESS) {
            LOGGER.error("vkCreateGraphicsPipelines failed for sodium chunks: {}",
                    VulkanResult.describe(result));
            return VK10.VK_NULL_HANDLE;
        }
        return handle.get(0);
    }

    private static long compileModule(ShaderCompiler compiler, LogicalDevice device,
                                      String source, int kind, String name) {
        ShaderCompiler.Result compiled = compiler.compile(source, kind, name, "main");
        if (!compiled.isSuccess()) {
            LOGGER.error("{} did not compile: {}", name, compiled.error());
            return VK10.VK_NULL_HANDLE;
        }
        return compiler.createModule(device, compiled.spirv());
    }

    private static void destroyModules(LogicalDevice device, long vertex, long fragment) {
        if (vertex != VK10.VK_NULL_HANDLE) {
            VK10.vkDestroyShaderModule(device.device(), vertex, null);
        }
        if (fragment != VK10.VK_NULL_HANDLE) {
            VK10.vkDestroyShaderModule(device.device(), fragment, null);
        }
    }

    private static void cleanup(LogicalDevice device, long descriptorSetLayout,
                                long descriptorPool, long sampler, long layout) {
        if (layout != VK10.VK_NULL_HANDLE) {
            VK10.vkDestroyPipelineLayout(device.device(), layout, null);
        }
        if (sampler != VK10.VK_NULL_HANDLE) {
            VK10.vkDestroySampler(device.device(), sampler, null);
        }
        if (descriptorPool != VK10.VK_NULL_HANDLE) {
            VK10.vkDestroyDescriptorPool(device.device(), descriptorPool, null);
        }
        if (descriptorSetLayout != VK10.VK_NULL_HANDLE) {
            VK10.vkDestroyDescriptorSetLayout(device.device(), descriptorSetLayout, null);
        }
    }
}
