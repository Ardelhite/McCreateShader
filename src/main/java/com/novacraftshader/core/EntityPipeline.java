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
 * The pipeline for the game's immediate-mode meshes: entities and block
 * entities in the {@code NEW_ENTITY} vertex format.
 *
 * <p>Differences from {@link TerrainPipeline}, each forced by the data:
 *
 * <ul>
 *   <li>the stride is 36 (position, colour, atlas UV, overlay UV -- skipped --
 *       lightmap UV, normal + padding);</li>
 *   <li>every draw may bind a different texture (each mob has its own), so
 *       the pool carries many one-image descriptor sets, one per mirrored GL
 *       texture, written once and bound per draw;</li>
 *   <li>the push constant grows to a mat4 plus the RenderSystem shader colour,
 *       which vanilla applies as a whole-mesh tint.</li>
 * </ul>
 */
public final class EntityPipeline implements AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(EntityPipeline.class);

    /** DefaultVertexFormat.NEW_ENTITY. */
    public static final int VERTEX_STRIDE = 36;

    /**
     * Which immediate format the pipeline consumes. The shader is shared --
     * position, colour, UV and lightmap mean the same thing in both -- only
     * the byte layout and the blend state differ.
     */
    public enum Kind {
        /** NEW_ENTITY: 36 bytes, opaque with alpha discard. */
        ENTITY,
        /** NEW_ENTITY drawn while GL blending was on: shadows, ghosts. */
        ENTITY_TRANSLUCENT,
        /** PARTICLE: 28 bytes, alpha blended, no depth writes. */
        PARTICLE,
        /** POSITION_COLOR_TEX_LIGHTMAP: text glyphs. Screen space, no depth. */
        TEXT,
        /** POSITION_TEX_COLOR: textured GUI quads. Screen space, no depth. */
        GUI_TEX,
        /** POSITION_COLOR: flat GUI fills. No texture, screen space. */
        GUI_COLOR,
        /** POSITION_TEX: GUI blits (hotbar, icons). Tint is the only colour. */
        GUI_BLIT,
        /** GUI_BLIT drawn with GL's multiplicative blend: the vignette. */
        GUI_BLIT_MULTIPLY,
        /** GUI_BLIT drawn with GL's inverting blend: the crosshair. */
        GUI_BLIT_INVERT,
        /**
         * TEXT drawn with a perspective projection: nameplates and signs.
         * World-placed, so the depth test applies (no write -- blended), and
         * it draws in the world phase where translucent water can veil it.
         * Appended last: the Metal bridge maps kinds by ordinal.
         */
        TEXT_WORLD
    }

    /** mat4 MVP + vec4 tint, column-major then rgba. */
    public static final int PUSH_CONSTANT_BYTES = 80;

    /** How many distinct textures can be mirrored before registration fails. */
    private static final int MAX_TEXTURES = 256;

    private static final String VERTEX_SHADER = """
            #version 450

            layout(push_constant) uniform PushData {
                mat4 mvp;
                vec4 tint;
            } push;

            layout(binding = 1) uniform sampler2D lightmapSampler;

            layout(location = 0) in vec3 inPosition;
            layout(location = 1) in vec4 inColor;
            layout(location = 2) in vec2 inUv;
            layout(location = 3) in uvec2 inLight;

            layout(location = 0) out vec4 fragColor;
            layout(location = 1) out vec2 fragUv;

            void main() {
                gl_Position = push.mvp * vec4(inPosition, 1.0);
                vec2 lightCoord = clamp(vec2(inLight) / 256.0, 0.03125, 0.96875);
                vec3 light = texture(lightmapSampler, lightCoord).rgb;
                fragColor = vec4(inColor.rgb * light, inColor.a) * push.tint;
                fragUv = inUv;
            }
            """;

    /**
     * NEW_ENTITY only: adds the overlay (binding 2, attribute 4) -- the 16x16
     * texture whose red row is the hurt flash and white row the flash of
     * creepers about to pop. Vanilla samples it per vertex and folds it into
     * the colour after texturing; the same mix happens in the fragment here.
     */
    private static final String VERTEX_SHADER_ENTITY = """
            #version 450

            layout(push_constant) uniform PushData {
                mat4 mvp;
                vec4 tint;
            } push;

            layout(binding = 1) uniform sampler2D lightmapSampler;
            layout(binding = 2) uniform sampler2D overlaySampler;

            layout(location = 0) in vec3 inPosition;
            layout(location = 1) in vec4 inColor;
            layout(location = 2) in vec2 inUv;
            layout(location = 4) in uvec2 inOverlay;
            layout(location = 3) in uvec2 inLight;

            layout(location = 0) out vec4 fragColor;
            layout(location = 1) out vec2 fragUv;
            layout(location = 2) out vec4 fragOverlay;

            void main() {
                gl_Position = push.mvp * vec4(inPosition, 1.0);
                vec2 lightCoord = clamp(vec2(inLight) / 256.0, 0.03125, 0.96875);
                vec3 light = texture(lightmapSampler, lightCoord).rgb;
                fragColor = vec4(inColor.rgb * light, inColor.a) * push.tint;
                fragUv = inUv;
                vec2 overlayCoord = (vec2(inOverlay & uvec2(0xFFFFu)) + 0.5) / 16.0;
                fragOverlay = texture(overlaySampler, overlayCoord);
            }
            """;

    private static final String FRAGMENT_SHADER_ENTITY = """
            #version 450

            layout(binding = 0) uniform sampler2D textureSampler;

            layout(location = 0) in vec4 fragColor;
            layout(location = 1) in vec2 fragUv;
            layout(location = 2) in vec4 fragOverlay;

            layout(location = 0) out vec4 outColor;

            void main() {
                vec4 texel = texture(textureSampler, fragUv);
                if (texel.a < 0.1) {
                    discard;
                }
                vec4 color = texel * fragColor;
                outColor = vec4(mix(fragOverlay.rgb, color.rgb, fragOverlay.a),
                        color.a);
            }
            """;

    private static final String FRAGMENT_SHADER = """
            #version 450

            layout(binding = 0) uniform sampler2D textureSampler;

            layout(location = 0) in vec4 fragColor;
            layout(location = 1) in vec2 fragUv;

            layout(location = 0) out vec4 outColor;

            void main() {
                vec4 texel = texture(textureSampler, fragUv);
                // Vanilla's entity cutout: transparent texels drop out.
                if (texel.a < 0.1) {
                    discard;
                }
                outColor = texel * fragColor;
            }
            """;

    /** For formats without a lightmap: textured GUI quads. */
    private static final String VERTEX_SHADER_NOLIGHT = """
            #version 450

            layout(push_constant) uniform PushData {
                mat4 mvp;
                vec4 tint;
            } push;

            layout(location = 0) in vec3 inPosition;
            layout(location = 1) in vec4 inColor;
            layout(location = 2) in vec2 inUv;

            layout(location = 0) out vec4 fragColor;
            layout(location = 1) out vec2 fragUv;

            void main() {
                gl_Position = push.mvp * vec4(inPosition, 1.0);
                fragColor = inColor * push.tint;
                fragUv = inUv;
            }
            """;

    /** For POSITION_COLOR: flat fills, no texture at all. */
    private static final String VERTEX_SHADER_PLAIN = """
            #version 450

            layout(push_constant) uniform PushData {
                mat4 mvp;
                vec4 tint;
            } push;

            layout(location = 0) in vec3 inPosition;
            layout(location = 1) in vec4 inColor;

            layout(location = 0) out vec4 fragColor;

            void main() {
                gl_Position = push.mvp * vec4(inPosition, 1.0);
                fragColor = inColor * push.tint;
            }
            """;

    /** For POSITION_TEX: position and UV only; the tint carries the colour. */
    private static final String VERTEX_SHADER_BLIT = """
            #version 450

            layout(push_constant) uniform PushData {
                mat4 mvp;
                vec4 tint;
            } push;

            layout(location = 0) in vec3 inPosition;
            layout(location = 2) in vec2 inUv;

            layout(location = 0) out vec4 fragColor;
            layout(location = 1) out vec2 fragUv;

            void main() {
                gl_Position = push.mvp * vec4(inPosition, 1.0);
                fragColor = push.tint;
                fragUv = inUv;
            }
            """;

    private static final String FRAGMENT_SHADER_PLAIN = """
            #version 450

            layout(location = 0) in vec4 fragColor;

            layout(location = 0) out vec4 outColor;

            void main() {
                outColor = fragColor;
            }
            """;

    private final LogicalDevice device;
    private final long descriptorSetLayout;
    private final long descriptorPool;
    private final long sampler;
    private final long clampSampler;
    private final long lightmapSampler;
    private final long layout;
    private final long pipeline;

    private EntityPipeline(LogicalDevice device, long descriptorSetLayout,
                           long descriptorPool, long sampler, long clampSampler,
                           long lightmapSampler, long layout, long pipeline) {
        this.device = device;
        this.descriptorSetLayout = descriptorSetLayout;
        this.descriptorPool = descriptorPool;
        this.sampler = sampler;
        this.clampSampler = clampSampler;
        this.lightmapSampler = lightmapSampler;
        this.layout = layout;
        this.pipeline = pipeline;
    }

    /** Build the pipeline against a target. Compiles its own shaders. */
    public static EntityPipeline create(VulkanContext context, LogicalDevice device,
                                        RenderTarget target, long pipelineCache) {
        return create(context, device, target, pipelineCache, Kind.ENTITY);
    }

    /** Build the pipeline for one immediate format. */
    public static EntityPipeline create(VulkanContext context, LogicalDevice device,
                                        RenderTarget target, long pipelineCache,
                                        Kind kind) {
        ShaderCompiler compiler = context.shaderCompiler();
        if (compiler == null) {
            LOGGER.error("The shader compiler is unavailable");
            return null;
        }
        String vertexSource = switch (kind) {
            case GUI_COLOR -> VERTEX_SHADER_PLAIN;
            case GUI_TEX -> VERTEX_SHADER_NOLIGHT;
            case GUI_BLIT, GUI_BLIT_MULTIPLY, GUI_BLIT_INVERT -> VERTEX_SHADER_BLIT;
            case ENTITY, ENTITY_TRANSLUCENT -> VERTEX_SHADER_ENTITY;
            default -> VERTEX_SHADER;
        };
        String fragmentSource = switch (kind) {
            case GUI_COLOR -> FRAGMENT_SHADER_PLAIN;
            case ENTITY, ENTITY_TRANSLUCENT -> FRAGMENT_SHADER_ENTITY;
            default -> FRAGMENT_SHADER;
        };
        long vertexModule = compileModule(compiler, device, vertexSource,
                Shaderc.shaderc_vertex_shader, "immediate-" + kind + ".vert");
        long fragmentModule = compileModule(compiler, device, fragmentSource,
                Shaderc.shaderc_fragment_shader, "immediate-" + kind + ".frag");
        if (vertexModule == VK10.VK_NULL_HANDLE || fragmentModule == VK10.VK_NULL_HANDLE) {
            destroyModules(device, vertexModule, fragmentModule);
            return null;
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorSetLayoutBinding.Buffer bindings =
                    VkDescriptorSetLayoutBinding.calloc(3, stack);
            bindings.get(0)
                    .binding(0)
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
            // The overlay (hurt flash). Only the entity shaders read it, but
            // the layout is shared by every kind's pipeline so the same sets
            // bind everywhere.
            bindings.get(2).binding(2)
                    .descriptorType(VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(1)
                    .stageFlags(VK10.VK_SHADER_STAGE_VERTEX_BIT
                            | VK10.VK_SHADER_STAGE_FRAGMENT_BIT);
            VkDescriptorSetLayoutCreateInfo setLayoutInfo =
                    VkDescriptorSetLayoutCreateInfo.calloc(stack)
                            .sType(VK10.VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO)
                            .pBindings(bindings);
            LongBuffer handle = stack.mallocLong(1);
            int result = VK10.vkCreateDescriptorSetLayout(
                    device.device(), setLayoutInfo, null, handle);
            if (result != VK10.VK_SUCCESS) {
                LOGGER.error("vkCreateDescriptorSetLayout failed: {}",
                        VulkanResult.describe(result));
                destroyModules(device, vertexModule, fragmentModule);
                return null;
            }
            long descriptorSetLayout = handle.get(0);

            VkDescriptorPoolSize.Buffer poolSizes = VkDescriptorPoolSize.calloc(1, stack);
            poolSizes.get(0)
                    .type(VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(MAX_TEXTURES * 3);
            VkDescriptorPoolCreateInfo poolInfo = VkDescriptorPoolCreateInfo.calloc(stack)
                    .sType(VK10.VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO)
                    .maxSets(MAX_TEXTURES)
                    .pPoolSizes(poolSizes);
            result = VK10.vkCreateDescriptorPool(device.device(), poolInfo, null, handle);
            if (result != VK10.VK_SUCCESS) {
                LOGGER.error("vkCreateDescriptorPool failed: {}",
                        VulkanResult.describe(result));
                VK10.vkDestroyDescriptorSetLayout(device.device(), descriptorSetLayout, null);
                destroyModules(device, vertexModule, fragmentModule);
                return null;
            }
            long descriptorPool = handle.get(0);

            // REPEAT, because that is GL's default wrap and vanilla depends on
            // it: rain (and other scrolling effects) tile their texture by
            // sampling far past v=1. Clamping smeared the texture's edge row
            // into unbroken curtain lines.
            VkSamplerCreateInfo samplerInfo = VkSamplerCreateInfo.calloc(stack)
                    .sType(VK10.VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO)
                    .magFilter(VK10.VK_FILTER_NEAREST)
                    .minFilter(VK10.VK_FILTER_NEAREST)
                    .mipmapMode(VK10.VK_SAMPLER_MIPMAP_MODE_NEAREST)
                    .addressModeU(VK10.VK_SAMPLER_ADDRESS_MODE_REPEAT)
                    .addressModeV(VK10.VK_SAMPLER_ADDRESS_MODE_REPEAT)
                    .addressModeW(VK10.VK_SAMPLER_ADDRESS_MODE_REPEAT);
            result = VK10.vkCreateSampler(device.device(), samplerInfo, null, handle);
            if (result != VK10.VK_SUCCESS) {
                LOGGER.error("vkCreateSampler failed: {}", VulkanResult.describe(result));
                VK10.vkDestroyDescriptorPool(device.device(), descriptorPool, null);
                VK10.vkDestroyDescriptorSetLayout(device.device(), descriptorSetLayout, null);
                destroyModules(device, vertexModule, fragmentModule);
                return null;
            }
            long sampler = handle.get(0);

            // The clamped twin, for textures whose GL wrap is clamped -- the
            // entity shadow relies on clamping to stay a single circle.
            samplerInfo.addressModeU(VK10.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeV(VK10.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeW(VK10.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE);
            result = VK10.vkCreateSampler(device.device(), samplerInfo, null, handle);
            if (result != VK10.VK_SUCCESS) {
                LOGGER.error("vkCreateSampler (clamp) failed: {}",
                        VulkanResult.describe(result));
                VK10.vkDestroySampler(device.device(), sampler, null);
                VK10.vkDestroyDescriptorPool(device.device(), descriptorPool, null);
                VK10.vkDestroyDescriptorSetLayout(device.device(), descriptorSetLayout, null);
                destroyModules(device, vertexModule, fragmentModule);
                return null;
            }
            long clampSampler = handle.get(0);

            samplerInfo.magFilter(VK10.VK_FILTER_LINEAR)
                    .minFilter(VK10.VK_FILTER_LINEAR);
            result = VK10.vkCreateSampler(device.device(), samplerInfo, null, handle);
            if (result != VK10.VK_SUCCESS) {
                LOGGER.error("vkCreateSampler (lightmap) failed: {}",
                        VulkanResult.describe(result));
                VK10.vkDestroySampler(device.device(), clampSampler, null);
                VK10.vkDestroySampler(device.device(), sampler, null);
                VK10.vkDestroyDescriptorPool(device.device(), descriptorPool, null);
                VK10.vkDestroyDescriptorSetLayout(device.device(), descriptorSetLayout, null);
                destroyModules(device, vertexModule, fragmentModule);
                return null;
            }
            long lightmapSampler = handle.get(0);

            VkPushConstantRange.Buffer pushRange = VkPushConstantRange.calloc(1, stack);
            pushRange.get(0)
                    .stageFlags(VK10.VK_SHADER_STAGE_VERTEX_BIT)
                    .offset(0)
                    .size(PUSH_CONSTANT_BYTES);
            VkPipelineLayoutCreateInfo layoutInfo = VkPipelineLayoutCreateInfo.calloc(stack)
                    .sType(VK10.VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO)
                    .pSetLayouts(stack.longs(descriptorSetLayout))
                    .pPushConstantRanges(pushRange);
            result = VK10.vkCreatePipelineLayout(device.device(), layoutInfo, null, handle);
            if (result != VK10.VK_SUCCESS) {
                LOGGER.error("vkCreatePipelineLayout failed: {}",
                        VulkanResult.describe(result));
                VK10.vkDestroySampler(device.device(), clampSampler, null);
                VK10.vkDestroySampler(device.device(), sampler, null);
                VK10.vkDestroyDescriptorPool(device.device(), descriptorPool, null);
                VK10.vkDestroyDescriptorSetLayout(device.device(), descriptorSetLayout, null);
                destroyModules(device, vertexModule, fragmentModule);
                return null;
            }
            long layout = handle.get(0);

            long pipeline = createPipeline(device, target, pipelineCache, stack,
                    vertexModule, fragmentModule, layout, kind);
            destroyModules(device, vertexModule, fragmentModule);
            if (pipeline == VK10.VK_NULL_HANDLE) {
                VK10.vkDestroyPipelineLayout(device.device(), layout, null);
                VK10.vkDestroySampler(device.device(), clampSampler, null);
                VK10.vkDestroySampler(device.device(), sampler, null);
                VK10.vkDestroyDescriptorPool(device.device(), descriptorPool, null);
                VK10.vkDestroyDescriptorSetLayout(device.device(), descriptorSetLayout, null);
                return null;
            }

            return new EntityPipeline(device, descriptorSetLayout, descriptorPool,
                    sampler, clampSampler, lightmapSampler, layout, pipeline);
        }
    }

    /**
     * A descriptor set pointing at one mirrored texture. Written once; the
     * caller caches and binds it per draw.
     *
     * @return the set, or VK_NULL_HANDLE when the pool is exhausted
     */
    public long registerTexture(GpuImage texture) {
        return registerTexture(texture, false);
    }

    private GpuImage lightmap;
    private GpuImage overlay;

    /** The mirrored lightmap every registered set samples at binding 1. */
    public void setLightmap(GpuImage image) {
        lightmap = image;
    }

    /** The mirrored overlay texture (hurt flash) at binding 2. */
    public void setOverlay(GpuImage image) {
        overlay = image;
    }

    /** As above, choosing the clamped sampler when GL's wrap was clamped. */
    public long registerTexture(GpuImage texture, boolean clamp) {
        if (lightmap == null || overlay == null) {
            // Sets are written once; without the lightmap the write would be
            // incomplete. Callers retry next frame.
            return VK10.VK_NULL_HANDLE;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorSetAllocateInfo allocateInfo = VkDescriptorSetAllocateInfo.calloc(stack)
                    .sType(VK10.VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO)
                    .descriptorPool(descriptorPool)
                    .pSetLayouts(stack.longs(descriptorSetLayout));
            LongBuffer handle = stack.mallocLong(1);
            int result = VK10.vkAllocateDescriptorSets(device.device(), allocateInfo, handle);
            if (result != VK10.VK_SUCCESS) {
                LOGGER.warn("Entity texture descriptor allocation failed: {}",
                        VulkanResult.describe(result));
                return VK10.VK_NULL_HANDLE;
            }
            long set = handle.get(0);

            VkDescriptorImageInfo.Buffer imageInfo = VkDescriptorImageInfo.calloc(1, stack);
            imageInfo.get(0)
                    .sampler(clamp ? clampSampler : sampler)
                    .imageView(texture.view())
                    .imageLayout(VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            VkDescriptorImageInfo.Buffer lightInfo = VkDescriptorImageInfo.calloc(1, stack);
            lightInfo.get(0)
                    .sampler(lightmapSampler)
                    .imageView(lightmap.view())
                    .imageLayout(VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            VkDescriptorImageInfo.Buffer overlayInfo = VkDescriptorImageInfo.calloc(1, stack);
            overlayInfo.get(0)
                    .sampler(clampSampler)
                    .imageView(overlay.view())
                    .imageLayout(VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(3, stack);
            writes.get(0)
                    .sType(VK10.VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                    .dstSet(set)
                    .dstBinding(0)
                    .descriptorType(VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(1)
                    .pImageInfo(imageInfo);
            writes.get(1)
                    .sType(VK10.VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                    .dstSet(set)
                    .dstBinding(1)
                    .descriptorType(VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(1)
                    .pImageInfo(lightInfo);
            writes.get(2)
                    .sType(VK10.VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                    .dstSet(set)
                    .dstBinding(2)
                    .descriptorType(VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(1)
                    .pImageInfo(overlayInfo);
            VK10.vkUpdateDescriptorSets(device.device(), writes, null);
            return set;
        }
    }

    public void bind(VkCommandBuffer commandBuffer) {
        VK10.vkCmdBindPipeline(commandBuffer,
                VK10.VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
    }

    /** One immediate mesh from the arena. */
    public void draw(VkCommandBuffer commandBuffer, GpuBuffer arena, long byteOffset,
                     long textureSet, GpuBuffer quadIndices, int indexCount,
                     ByteBuffer pushConstants) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VK10.vkCmdBindDescriptorSets(commandBuffer,
                    VK10.VK_PIPELINE_BIND_POINT_GRAPHICS, layout, 0,
                    stack.longs(textureSet), null);
            VK10.vkCmdBindVertexBuffers(commandBuffer, 0,
                    stack.longs(arena.handle()), stack.longs(byteOffset));
        }
        VK10.vkCmdPushConstants(commandBuffer, layout,
                VK10.VK_SHADER_STAGE_VERTEX_BIT, 0, pushConstants);
        VK10.vkCmdBindIndexBuffer(commandBuffer, quadIndices.handle(), 0,
                VK10.VK_INDEX_TYPE_UINT32);
        VK10.vkCmdDrawIndexed(commandBuffer, indexCount, 1, 0, 0, 0);
    }

    @Override
    public void close() {
        if (pipeline != VK10.VK_NULL_HANDLE) {
            VK10.vkDestroyPipeline(device.device(), pipeline, null);
        }
        VK10.vkDestroyPipelineLayout(device.device(), layout, null);
        VK10.vkDestroySampler(device.device(), lightmapSampler, null);
        VK10.vkDestroySampler(device.device(), clampSampler, null);
        VK10.vkDestroySampler(device.device(), sampler, null);
        VK10.vkDestroyDescriptorPool(device.device(), descriptorPool, null);
        VK10.vkDestroyDescriptorSetLayout(device.device(), descriptorSetLayout, null);
    }

    // ---- helpers ----

    private static long createPipeline(LogicalDevice device, RenderTarget target,
                                       long pipelineCache, MemoryStack stack,
                                       long vertexModule, long fragmentModule,
                                       long layout, Kind kind) {
        boolean blended = kind != Kind.ENTITY;
        // Screen-space kinds ignore the depth buffer entirely: vanilla clears
        // depth before the GUI, and inside the shared pass draw order is the
        // stacking rule. TEXT_WORLD is the deliberate exception: a nameplate
        // sits in the world and must lose the depth test against terrain.
        boolean screenSpace = kind == Kind.TEXT || kind == Kind.GUI_TEX
                || kind == Kind.GUI_COLOR || kind == Kind.GUI_BLIT
                || kind == Kind.GUI_BLIT_MULTIPLY || kind == Kind.GUI_BLIT_INVERT;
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

        // The same semantics at each format's own offsets.
        int stride;
        int colorOffset = -1;
        int uvOffset = -1;
        int lightOffset = -1;
        switch (kind) {
            case PARTICLE -> { stride = 28; uvOffset = 12; colorOffset = 20; lightOffset = 24; }
            case TEXT, TEXT_WORLD -> { stride = 28; colorOffset = 12; uvOffset = 16; lightOffset = 24; }
            case GUI_TEX -> { stride = 24; uvOffset = 12; colorOffset = 20; }
            case GUI_COLOR -> { stride = 16; colorOffset = 12; }
            case GUI_BLIT, GUI_BLIT_MULTIPLY, GUI_BLIT_INVERT ->
                    { stride = 20; uvOffset = 12; }
            default -> { stride = VERTEX_STRIDE; colorOffset = 12; uvOffset = 16; lightOffset = 28; }
        }
        VkVertexInputBindingDescription.Buffer binding =
                VkVertexInputBindingDescription.calloc(1, stack);
        binding.get(0).binding(0).stride(stride)
                .inputRate(VK10.VK_VERTEX_INPUT_RATE_VERTEX);

        boolean hasOverlay = kind == Kind.ENTITY || kind == Kind.ENTITY_TRANSLUCENT;
        int attributeCount = 1 + (colorOffset >= 0 ? 1 : 0)
                + (uvOffset >= 0 ? 1 : 0) + (lightOffset >= 0 ? 1 : 0)
                + (hasOverlay ? 1 : 0);
        VkVertexInputAttributeDescription.Buffer attributes =
                VkVertexInputAttributeDescription.calloc(attributeCount, stack);
        attributes.get(0).location(0).binding(0)
                .format(VK10.VK_FORMAT_R32G32B32_SFLOAT).offset(0);
        int slot = 1;
        if (colorOffset >= 0) {
            attributes.get(slot).location(1).binding(0)
                    .format(VK10.VK_FORMAT_R8G8B8A8_UNORM).offset(colorOffset);
            slot++;
        }
        if (uvOffset >= 0) {
            attributes.get(slot).location(2).binding(0)
                    .format(VK10.VK_FORMAT_R32G32_SFLOAT).offset(uvOffset);
            slot++;
        }
        if (lightOffset >= 0) {
            attributes.get(slot).location(3).binding(0)
                    .format(VK10.VK_FORMAT_R16G16_UINT).offset(lightOffset);
            slot++;
        }
        if (hasOverlay) {
            // NEW_ENTITY's overlay UV at 24, between atlas UV and lightmap.
            attributes.get(slot).location(4).binding(0)
                    .format(VK10.VK_FORMAT_R16G16_UINT).offset(24);
        }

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
                        .pViewports(viewport)
                        .pScissors(scissor);

        VkPipelineRasterizationStateCreateInfo rasterization =
                VkPipelineRasterizationStateCreateInfo.calloc(stack)
                        .sType(VK10.VK_STRUCTURE_TYPE_PIPELINE_RASTERIZATION_STATE_CREATE_INFO)
                        .polygonMode(VK10.VK_POLYGON_MODE_FILL)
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
                        .depthTestEnable(!screenSpace)
                        .depthWriteEnable(!blended && !screenSpace)
                        .depthCompareOp(VK10.VK_COMPARE_OP_LESS);

        VkPipelineColorBlendAttachmentState.Buffer blendAttachment =
                VkPipelineColorBlendAttachmentState.calloc(1, stack);
        blendAttachment.get(0)
                .blendEnable(blended)
                .colorWriteMask(VK10.VK_COLOR_COMPONENT_R_BIT
                        | VK10.VK_COLOR_COMPONENT_G_BIT
                        | VK10.VK_COLOR_COMPONENT_B_BIT
                        | VK10.VK_COLOR_COMPONENT_A_BIT);
        if (blended) {
            switch (kind) {
                // GL's vignette blend: dst * (1 - src).
                case GUI_BLIT_MULTIPLY -> blendAttachment.get(0)
                        .srcColorBlendFactor(VK10.VK_BLEND_FACTOR_ZERO)
                        .dstColorBlendFactor(VK10.VK_BLEND_FACTOR_ONE_MINUS_SRC_COLOR)
                        .colorBlendOp(VK10.VK_BLEND_OP_ADD)
                        .srcAlphaBlendFactor(VK10.VK_BLEND_FACTOR_ZERO)
                        .dstAlphaBlendFactor(VK10.VK_BLEND_FACTOR_ONE)
                        .alphaBlendOp(VK10.VK_BLEND_OP_ADD);
                // GL's crosshair blend: invert against the destination.
                case GUI_BLIT_INVERT -> blendAttachment.get(0)
                        .srcColorBlendFactor(VK10.VK_BLEND_FACTOR_ONE_MINUS_DST_COLOR)
                        .dstColorBlendFactor(VK10.VK_BLEND_FACTOR_ONE_MINUS_SRC_COLOR)
                        .colorBlendOp(VK10.VK_BLEND_OP_ADD)
                        .srcAlphaBlendFactor(VK10.VK_BLEND_FACTOR_ONE)
                        .dstAlphaBlendFactor(VK10.VK_BLEND_FACTOR_ZERO)
                        .alphaBlendOp(VK10.VK_BLEND_OP_ADD);
                default -> blendAttachment.get(0)
                        .srcColorBlendFactor(VK10.VK_BLEND_FACTOR_SRC_ALPHA)
                        .dstColorBlendFactor(VK10.VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA)
                        .colorBlendOp(VK10.VK_BLEND_OP_ADD)
                        .srcAlphaBlendFactor(VK10.VK_BLEND_FACTOR_ONE)
                        .dstAlphaBlendFactor(VK10.VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA)
                        .alphaBlendOp(VK10.VK_BLEND_OP_ADD);
            }
        }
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
            LOGGER.error("vkCreateGraphicsPipelines failed for entities: {}",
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
}
