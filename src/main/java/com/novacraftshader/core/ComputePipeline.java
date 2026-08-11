package com.novacraftshader.core;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkComputePipelineCreateInfo;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.lwjgl.vulkan.VkDescriptorSetAllocateInfo;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkPushConstantRange;
import org.lwjgl.vulkan.VkWriteDescriptorSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

/**
 * A compute pipeline over a set of storage buffers.
 *
 * <p>The binding layout is stated by the caller rather than hard-coded. The
 * implementation this replaces baked in two bindings for terrain rendering,
 * which meant every other shader had to either match that shape or bypass the
 * class entirely.
 *
 * <p>Bindings are numbered 0..n-1 in set 0, all of them storage buffers visible
 * to the compute stage, and the declared layout is checked against the compiled
 * SPIR-V before the pipeline is built.
 *
 * <p>Descriptor sets are pooled, one per dispatch. An earlier version kept a
 * single set and rewrote it on every dispatch, which is fine as long as no two
 * dispatches overlap -- and wrong the moment one does, because the second
 * rewrites bindings the first is still reading. Validation reports it as
 * {@code VUID-vkUpdateDescriptorSets-None-03047}; without a layer it is a race
 * that produces plausible wrong numbers.
 */
public final class ComputePipeline implements AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(ComputePipeline.class);

    /**
     * How many dispatches may be in flight against one program.
     *
     * <p>Sets are recycled when a dispatch completes, so this bounds concurrent
     * work rather than total work. Generous enough that a per-frame consumer
     * never meets it, small enough that the pool costs nothing.
     */
    private static final int IN_FLIGHT_SETS = 64;

    private final LogicalDevice device;
    private final long descriptorSetLayout;
    private final long pipelineLayout;
    private final long pipeline;
    private final long descriptorPool;
    private final long shaderModule;
    private final int pushConstantSize;
    private final int storageBuffers;

    /** Sets returned by completed dispatches, ready to be handed out again. */
    private final Deque<Long> freeSets = new ArrayDeque<>();
    private int allocatedSets;

    private ComputePipeline(LogicalDevice device, long descriptorSetLayout, long pipelineLayout,
                            long pipeline, long descriptorPool, long shaderModule,
                            int pushConstantSize, int storageBuffers) {
        this.device = device;
        this.descriptorSetLayout = descriptorSetLayout;
        this.pipelineLayout = pipelineLayout;
        this.pipeline = pipeline;
        this.descriptorPool = descriptorPool;
        this.shaderModule = shaderModule;
        this.pushConstantSize = pushConstantSize;
        this.storageBuffers = storageBuffers;
    }

    /**
     * Check a declared layout against what the compiled shader actually asks
     * for.
     *
     * <p>Both sides of this contract are written by hand and nothing else
     * compares them. A mismatch does not fail loudly: a descriptor that goes
     * unwritten reads as zeros, and the run produces plausible wrong numbers.
     *
     * @param spirv            the compiled shader
     * @param storageBuffers   how many storage buffers the caller declared
     * @param pushConstantSize declared push constant bytes, or 0 for none
     * @param entryPoint       the entry point the caller will use
     * @return null when they agree, or a description of the disagreement
     */
    public static String checkContract(byte[] spirv, int storageBuffers,
                                       int pushConstantSize, String entryPoint) {
        var reflected = SpirvReflection.reflect(spirv);
        if (reflected.isEmpty()) {
            // Not fatal. Reflection is a cross-check, and refusing to run
            // because the check itself could not be made would be worse than
            // running without it.
            return null;
        }

        SpirvReflection.Contract contract = reflected.get();

        if (!contract.entryPoints().isEmpty()
                && !contract.entryPoints().contains(entryPoint)) {
            return "Shader declares entry point(s) " + contract.entryPoints()
                    + " but the pipeline asks for '" + entryPoint + "'.";
        }

        List<SpirvReflection.Binding> declared = contract.storageBuffers();
        if (declared.size() != storageBuffers) {
            return "Shader binds " + declared.size() + " storage buffer(s) " + declared
                    + " but the pipeline declares " + storageBuffers + ".";
        }

        for (int i = 0; i < declared.size(); i++) {
            if (declared.get(i).binding() != i) {
                return "Storage buffers must occupy bindings 0.." + (declared.size() - 1)
                        + " in set 0; the shader uses " + declared + ".";
            }
        }

        if (contract.hasPushConstants() && pushConstantSize <= 0) {
            return "Shader declares a push constant block but the pipeline reserves "
                    + "no push constant range.";
        }
        if (!contract.hasPushConstants() && pushConstantSize > 0) {
            return "Pipeline reserves " + pushConstantSize + " push constant byte(s) "
                    + "but the shader declares no push constant block.";
        }

        return null;
    }

    /**
     * Build a pipeline.
     *
     * <p>When the shader's SPIR-V is supplied, the declared layout is checked
     * against it first and creation is refused on a mismatch.
     *
     * @param device           the device to build on
     * @param shaderModule     a compiled compute shader; this takes ownership
     * @param spirv            the bytecode behind the module, or null to skip
     *                         the contract check
     * @param storageBuffers   how many storage buffers the shader binds
     * @param pushConstantSize push constant bytes, or 0 for none
     * @param entryPoint       the shader entry point
     * @param pipelineCache    a VkPipelineCache to reuse compiled code through,
     *                         or VK_NULL_HANDLE for none
     * @return the pipeline, or null if it could not be built
     */
    public static ComputePipeline create(LogicalDevice device, long shaderModule, byte[] spirv,
                                         int storageBuffers, int pushConstantSize,
                                         String entryPoint, long pipelineCache) {
        if (storageBuffers <= 0) {
            LOGGER.error("A compute pipeline needs at least one storage buffer binding");
            return null;
        }

        if (spirv != null) {
            String mismatch = checkContract(spirv, storageBuffers, pushConstantSize, entryPoint);
            if (mismatch != null) {
                LOGGER.error("Shader binding contract mismatch: {}", mismatch);
                VK10.vkDestroyShaderModule(device.device(), shaderModule, null);
                return null;
            }
        }

        long setLayout = VK10.VK_NULL_HANDLE;
        long pipelineLayout = VK10.VK_NULL_HANDLE;
        long pipeline = VK10.VK_NULL_HANDLE;
        long pool = VK10.VK_NULL_HANDLE;

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorSetLayoutBinding.Buffer bindings =
                    VkDescriptorSetLayoutBinding.calloc(storageBuffers, stack);
            for (int i = 0; i < storageBuffers; i++) {
                bindings.get(i)
                        .binding(i)
                        .descriptorType(VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                        .descriptorCount(1)
                        .stageFlags(VK10.VK_SHADER_STAGE_COMPUTE_BIT);
            }

            VkDescriptorSetLayoutCreateInfo layoutInfo =
                    VkDescriptorSetLayoutCreateInfo.calloc(stack)
                            .sType(VK10.VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO)
                            .pBindings(bindings);

            LongBuffer handle = stack.mallocLong(1);
            int result = VK10.vkCreateDescriptorSetLayout(
                    device.device(), layoutInfo, null, handle);
            if (result != VK10.VK_SUCCESS) {
                LOGGER.error("vkCreateDescriptorSetLayout failed: {}",
                        VulkanResult.describe(result));
                return null;
            }
            setLayout = handle.get(0);

            VkPipelineLayoutCreateInfo pipelineLayoutInfo =
                    VkPipelineLayoutCreateInfo.calloc(stack)
                            .sType(VK10.VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO)
                            .pSetLayouts(stack.longs(setLayout));

            if (pushConstantSize > 0) {
                VkPushConstantRange.Buffer range = VkPushConstantRange.calloc(1, stack);
                range.get(0)
                        .stageFlags(VK10.VK_SHADER_STAGE_COMPUTE_BIT)
                        .offset(0)
                        .size(pushConstantSize);
                pipelineLayoutInfo.pPushConstantRanges(range);
            }

            result = VK10.vkCreatePipelineLayout(
                    device.device(), pipelineLayoutInfo, null, handle);
            if (result != VK10.VK_SUCCESS) {
                LOGGER.error("vkCreatePipelineLayout failed: {}",
                        VulkanResult.describe(result));
                destroy(device, setLayout, VK10.VK_NULL_HANDLE, VK10.VK_NULL_HANDLE,
                        VK10.VK_NULL_HANDLE, shaderModule);
                return null;
            }
            pipelineLayout = handle.get(0);

            VkComputePipelineCreateInfo.Buffer pipelineInfo =
                    VkComputePipelineCreateInfo.calloc(1, stack);
            pipelineInfo.get(0)
                    .sType(VK10.VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO)
                    .layout(pipelineLayout);
            pipelineInfo.get(0).stage()
                    .sType(VK10.VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO)
                    .stage(VK10.VK_SHADER_STAGE_COMPUTE_BIT)
                    .module(shaderModule)
                    .pName(stack.UTF8(entryPoint));

            result = VK10.vkCreateComputePipelines(
                    device.device(), pipelineCache, pipelineInfo, null, handle);
            if (result != VK10.VK_SUCCESS) {
                LOGGER.error("vkCreateComputePipelines failed: {}",
                        VulkanResult.describe(result));
                destroy(device, setLayout, pipelineLayout, VK10.VK_NULL_HANDLE,
                        VK10.VK_NULL_HANDLE, shaderModule);
                return null;
            }
            pipeline = handle.get(0);

            VkDescriptorPoolSize.Buffer poolSizes = VkDescriptorPoolSize.calloc(1, stack);
            poolSizes.get(0)
                    .type(VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                    .descriptorCount(storageBuffers * IN_FLIGHT_SETS);

            VkDescriptorPoolCreateInfo poolInfo = VkDescriptorPoolCreateInfo.calloc(stack)
                    .sType(VK10.VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO)
                    // Sets are handed back individually as dispatches finish,
                    // which needs this flag; without it a set can only be
                    // released by resetting the whole pool.
                    .flags(VK10.VK_DESCRIPTOR_POOL_CREATE_FREE_DESCRIPTOR_SET_BIT)
                    .pPoolSizes(poolSizes)
                    .maxSets(IN_FLIGHT_SETS);

            result = VK10.vkCreateDescriptorPool(device.device(), poolInfo, null, handle);
            if (result != VK10.VK_SUCCESS) {
                LOGGER.error("vkCreateDescriptorPool failed: {}",
                        VulkanResult.describe(result));
                destroy(device, setLayout, pipelineLayout, pipeline,
                        VK10.VK_NULL_HANDLE, shaderModule);
                return null;
            }
            pool = handle.get(0);

            return new ComputePipeline(device, setLayout, pipelineLayout, pipeline,
                    pool, shaderModule, pushConstantSize, storageBuffers);
        }
    }

    /**
     * Take a descriptor set and point it at these buffers.
     *
     * <p>One set per dispatch. The caller returns it with
     * {@link #releaseDescriptorSet} once the work has finished, not before.
     *
     * @param buffers buffers in binding order
     * @return the set handle, or {@code VK_NULL_HANDLE} if none was available
     */
    public synchronized long acquireDescriptorSet(List<GpuBuffer> buffers) {
        Long reused = freeSets.poll();
        long set;

        if (reused != null) {
            set = reused;
        } else {
            if (allocatedSets >= IN_FLIGHT_SETS) {
                LOGGER.error("All {} descriptor sets are in flight. Close finished tasks "
                        + "before dispatching more work.", IN_FLIGHT_SETS);
                return VK10.VK_NULL_HANDLE;
            }
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkDescriptorSetAllocateInfo allocateInfo =
                        VkDescriptorSetAllocateInfo.calloc(stack)
                                .sType(VK10.VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO)
                                .descriptorPool(descriptorPool)
                                .pSetLayouts(stack.longs(descriptorSetLayout));

                LongBuffer handle = stack.mallocLong(1);
                int result = VK10.vkAllocateDescriptorSets(
                        device.device(), allocateInfo, handle);
                if (result != VK10.VK_SUCCESS) {
                    LOGGER.error("vkAllocateDescriptorSets failed: {}",
                            VulkanResult.describe(result));
                    return VK10.VK_NULL_HANDLE;
                }
                set = handle.get(0);
                allocatedSets++;
            }
        }

        writeBindings(set, buffers);
        return set;
    }

    /** Hand a descriptor set back, once the dispatch that used it has finished. */
    public synchronized void releaseDescriptorSet(long set) {
        if (set != VK10.VK_NULL_HANDLE) {
            freeSets.add(set);
        }
    }

    /**
     * Record a dispatch.
     *
     * @param commandBuffer  the buffer to record into
     * @param descriptorSet  a set from {@link #acquireDescriptorSet}
     * @param pushConstants  push constant data, or null if the pipeline has none
     * @param groupsX        workgroups in x
     */
    public void dispatch(VkCommandBuffer commandBuffer, long descriptorSet,
                         ByteBuffer pushConstants, int groupsX) {
        VK10.vkCmdBindPipeline(commandBuffer, VK10.VK_PIPELINE_BIND_POINT_COMPUTE, pipeline);

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VK10.vkCmdBindDescriptorSets(commandBuffer, VK10.VK_PIPELINE_BIND_POINT_COMPUTE,
                    pipelineLayout, 0, stack.longs(descriptorSet), null);
        }

        if (pushConstants != null && pushConstantSize > 0) {
            VK10.vkCmdPushConstants(commandBuffer, pipelineLayout,
                    VK10.VK_SHADER_STAGE_COMPUTE_BIT, 0, pushConstants);
        }

        VK10.vkCmdDispatch(commandBuffer, groupsX, 1, 1);
    }

    /** How many storage buffers this pipeline binds. */
    public int storageBuffers() {
        return storageBuffers;
    }

    @Override
    public void close() {
        destroy(device, descriptorSetLayout, pipelineLayout, pipeline,
                descriptorPool, shaderModule);
    }

    private void writeBindings(long set, List<GpuBuffer> buffers) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkWriteDescriptorSet.Buffer writes =
                    VkWriteDescriptorSet.calloc(buffers.size(), stack);

            for (int i = 0; i < buffers.size(); i++) {
                VkDescriptorBufferInfo.Buffer info = VkDescriptorBufferInfo.calloc(1, stack);
                info.get(0)
                        .buffer(buffers.get(i).handle())
                        .offset(0)
                        .range(buffers.get(i).size());

                writes.get(i)
                        .sType(VK10.VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                        .dstSet(set)
                        .dstBinding(i)
                        .dstArrayElement(0)
                        // Must be set explicitly. LWJGL's pBufferInfo writes the
                        // pointer and nothing else, because descriptorCount is
                        // shared with pImageInfo and pTexelBufferView and it
                        // cannot know which one is meant. Left at the zero it
                        // was calloc'd to, vkUpdateDescriptorSets updates
                        // nothing, the set stays empty, and the shader reads and
                        // writes into the void -- silently, since the layer that
                        // would have caught it is unavailable on MoltenVK.
                        .descriptorCount(1)
                        .descriptorType(VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                        .pBufferInfo(info);
            }

            VK10.vkUpdateDescriptorSets(device.device(), writes, null);
        }
    }

    private static void destroy(LogicalDevice device, long setLayout, long pipelineLayout,
                                long pipeline, long pool, long module) {
        if (pool != VK10.VK_NULL_HANDLE) {
            // Destroying the pool frees the sets allocated from it.
            VK10.vkDestroyDescriptorPool(device.device(), pool, null);
        }
        if (pipeline != VK10.VK_NULL_HANDLE) {
            VK10.vkDestroyPipeline(device.device(), pipeline, null);
        }
        if (pipelineLayout != VK10.VK_NULL_HANDLE) {
            VK10.vkDestroyPipelineLayout(device.device(), pipelineLayout, null);
        }
        if (setLayout != VK10.VK_NULL_HANDLE) {
            VK10.vkDestroyDescriptorSetLayout(device.device(), setLayout, null);
        }
        if (module != VK10.VK_NULL_HANDLE) {
            VK10.vkDestroyShaderModule(device.device(), module, null);
        }
    }
}
