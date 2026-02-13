package com.novacraft.client.render.backend.vulkan;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.LongBuffer;

import static com.novacraft.client.render.backend.vulkan.VulkanUtil.vkCheck;

/**
 * Manages Vulkan descriptor set layouts, pools, and allocation.
 */
public final class VulkanDescriptor {

    private final VulkanDevice vulkanDevice;

    private long descriptorSetLayout = VK12.VK_NULL_HANDLE;
    private long descriptorPool = VK12.VK_NULL_HANDLE;
    private long[] descriptorSets;

    public VulkanDescriptor(VulkanDevice vulkanDevice) {
        this.vulkanDevice = vulkanDevice;
    }

    /**
     * Create a descriptor set layout for the terrain pipeline.
     * Binding 0: Uniform buffer (MVP matrices)
     * Binding 1: Combined image sampler (block atlas)
     */
    public void createLayout() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorSetLayoutBinding.Buffer bindings =
                    VkDescriptorSetLayoutBinding.calloc(2, stack);

            // Binding 0: UBO (vertex shader)
            bindings.get(0)
                    .binding(0)
                    .descriptorType(VK12.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER)
                    .descriptorCount(1)
                    .stageFlags(VK12.VK_SHADER_STAGE_VERTEX_BIT);

            // Binding 1: Sampler (fragment shader)
            bindings.get(1)
                    .binding(1)
                    .descriptorType(VK12.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(1)
                    .stageFlags(VK12.VK_SHADER_STAGE_FRAGMENT_BIT);

            VkDescriptorSetLayoutCreateInfo layoutInfo = VkDescriptorSetLayoutCreateInfo.calloc(stack)
                    .sType(VK12.VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO)
                    .pBindings(bindings);

            LongBuffer pLayout = stack.mallocLong(1);
            vkCheck(VK12.vkCreateDescriptorSetLayout(vulkanDevice.getDevice(), layoutInfo, null, pLayout),
                    "vkCreateDescriptorSetLayout");
            descriptorSetLayout = pLayout.get(0);
        }
    }

    /**
     * Create a descriptor pool.
     * @param maxSets maximum number of descriptor sets that can be allocated
     */
    public void createPool(int maxSets) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorPoolSize.Buffer poolSizes = VkDescriptorPoolSize.calloc(2, stack);
            poolSizes.get(0).type(VK12.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(maxSets);
            poolSizes.get(1).type(VK12.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(maxSets);

            VkDescriptorPoolCreateInfo poolInfo = VkDescriptorPoolCreateInfo.calloc(stack)
                    .sType(VK12.VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO)
                    .pPoolSizes(poolSizes)
                    .maxSets(maxSets);

            LongBuffer pPool = stack.mallocLong(1);
            vkCheck(VK12.vkCreateDescriptorPool(vulkanDevice.getDevice(), poolInfo, null, pPool),
                    "vkCreateDescriptorPool");
            descriptorPool = pPool.get(0);
        }
    }

    /**
     * Allocate descriptor sets.
     * @param count number of sets to allocate
     */
    public void allocateSets(int count) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer layouts = stack.mallocLong(count);
            for (int i = 0; i < count; i++) {
                layouts.put(i, descriptorSetLayout);
            }

            VkDescriptorSetAllocateInfo allocInfo = VkDescriptorSetAllocateInfo.calloc(stack)
                    .sType(VK12.VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO)
                    .descriptorPool(descriptorPool)
                    .pSetLayouts(layouts);

            LongBuffer pSets = stack.mallocLong(count);
            vkCheck(VK12.vkAllocateDescriptorSets(vulkanDevice.getDevice(), allocInfo, pSets),
                    "vkAllocateDescriptorSets");

            descriptorSets = new long[count];
            for (int i = 0; i < count; i++) {
                descriptorSets[i] = pSets.get(i);
            }
        }
    }

    /**
     * Update a descriptor set with buffer and image bindings.
     */
    public void updateSet(int setIndex, long uniformBuffer, long uniformBufferSize,
                          long imageView, long sampler) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorBufferInfo.Buffer bufferInfo = VkDescriptorBufferInfo.calloc(1, stack)
                    .buffer(uniformBuffer)
                    .offset(0)
                    .range(uniformBufferSize);

            VkDescriptorImageInfo.Buffer imageInfo = VkDescriptorImageInfo.calloc(1, stack)
                    .imageLayout(VK12.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                    .imageView(imageView)
                    .sampler(sampler);

            VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(2, stack);

            writes.get(0)
                    .sType(VK12.VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                    .dstSet(descriptorSets[setIndex])
                    .dstBinding(0)
                    .dstArrayElement(0)
                    .descriptorType(VK12.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER)
                    .pBufferInfo(bufferInfo);

            writes.get(1)
                    .sType(VK12.VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                    .dstSet(descriptorSets[setIndex])
                    .dstBinding(1)
                    .dstArrayElement(0)
                    .descriptorType(VK12.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .pImageInfo(imageInfo);

            VK12.vkUpdateDescriptorSets(vulkanDevice.getDevice(), writes, null);
        }
    }

    public void destroy() {
        VkDevice device = vulkanDevice.getDevice();
        if (descriptorPool != VK12.VK_NULL_HANDLE) {
            VK12.vkDestroyDescriptorPool(device, descriptorPool, null);
            descriptorPool = VK12.VK_NULL_HANDLE;
        }
        if (descriptorSetLayout != VK12.VK_NULL_HANDLE) {
            VK12.vkDestroyDescriptorSetLayout(device, descriptorSetLayout, null);
            descriptorSetLayout = VK12.VK_NULL_HANDLE;
        }
    }

    public long getDescriptorSetLayout() { return descriptorSetLayout; }
    public long getDescriptorSet(int index) { return descriptorSets[index]; }
}
