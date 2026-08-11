package com.novacraftshader.core;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkBufferCreateInfo;
import org.lwjgl.vulkan.VkMappedMemoryRange;
import org.lwjgl.vulkan.VkMemoryRequirements;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;

/**
 * A buffer and the memory behind it.
 *
 * <p>Host access goes through {@link #write} and {@link #read}, which handle
 * the part that is easy to get wrong: memory that is host-visible but not
 * host-coherent needs an explicit flush after writing and an invalidate before
 * reading, at a granularity the device dictates. Skipping it works on desktop
 * discrete GPUs, where the mapped memory happens to be coherent, and silently
 * returns stale data elsewhere.
 */
public final class GpuBuffer implements AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(GpuBuffer.class);

    private final LogicalDevice device;
    private final DeviceMemory allocator;
    private final long handle;
    private final DeviceMemory.Allocation memory;
    private final long size;

    private GpuBuffer(LogicalDevice device, DeviceMemory allocator,
                      long handle, DeviceMemory.Allocation memory, long size) {
        this.device = device;
        this.allocator = allocator;
        this.handle = handle;
        this.memory = memory;
        this.size = size;
    }

    /**
     * Create a buffer.
     *
     * @param device    the device to create it on
     * @param allocator where its memory comes from
     * @param size      bytes
     * @param usage     {@code VK_BUFFER_USAGE_*} flags
     * @param use       what the memory is for
     * @return the buffer, or null if it could not be created
     */
    public static GpuBuffer create(LogicalDevice device, DeviceMemory allocator,
                                   long size, int usage, DeviceMemory.Use use) {
        if (size <= 0) {
            LOGGER.error("Refusing to create a buffer of {} bytes", size);
            return null;
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferCreateInfo createInfo = VkBufferCreateInfo.calloc(stack)
                    .sType(VK10.VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO)
                    .size(size)
                    .usage(usage)
                    .sharingMode(VK10.VK_SHARING_MODE_EXCLUSIVE);

            LongBuffer pBuffer = stack.mallocLong(1);
            int result = VK10.vkCreateBuffer(device.device(), createInfo, null, pBuffer);
            if (result != VK10.VK_SUCCESS) {
                LOGGER.error("vkCreateBuffer failed: {}", VulkanResult.describe(result));
                return null;
            }
            long handle = pBuffer.get(0);

            VkMemoryRequirements requirements = VkMemoryRequirements.malloc(stack);
            VK10.vkGetBufferMemoryRequirements(device.device(), handle, requirements);

            DeviceMemory.Allocation memory = allocator.allocate(requirements, use);
            if (memory == null) {
                VK10.vkDestroyBuffer(device.device(), handle, null);
                return null;
            }

            result = VK10.vkBindBufferMemory(device.device(), handle, memory.handle(), 0);
            if (result != VK10.VK_SUCCESS) {
                LOGGER.error("vkBindBufferMemory failed: {}", VulkanResult.describe(result));
                allocator.free(memory);
                VK10.vkDestroyBuffer(device.device(), handle, null);
                return null;
            }

            return new GpuBuffer(device, allocator, handle, memory, size);
        }
    }

    public long handle() {
        return handle;
    }

    public long size() {
        return size;
    }

    public boolean isHostVisible() {
        return memory.hostVisible();
    }

    /**
     * Copy data into the buffer.
     *
     * @param source data to copy; its remaining bytes must fit
     * @return null on success, or the reason it failed
     */
    public String write(ByteBuffer source) {
        if (!memory.hostVisible()) {
            return "Buffer memory is not host-visible; upload through a staging buffer.";
        }
        int length = source.remaining();
        if (length > size) {
            return "Tried to write " + length + " bytes into a " + size + " byte buffer.";
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer pData = stack.mallocPointer(1);
            int result = VK10.vkMapMemory(device.device(), memory.handle(), 0, size, 0, pData);
            if (result != VK10.VK_SUCCESS) {
                return "vkMapMemory failed: " + VulkanResult.describe(result);
            }

            pData.getByteBuffer(0, (int) Math.min(size, Integer.MAX_VALUE)).put(source);

            if (!memory.hostCoherent()) {
                flushOrInvalidate(stack, length, true);
            }
            VK10.vkUnmapMemory(device.device(), memory.handle());
        }
        return null;
    }

    /**
     * Copy data into the buffer at an offset.
     *
     * <p>For arena-style use, where one buffer carries many appended meshes and
     * the caller tracks the cursor.
     *
     * @return null on success, or the reason it failed
     */
    public String write(ByteBuffer source, long offset) {
        if (!memory.hostVisible()) {
            return "Buffer memory is not host-visible; upload through a staging buffer.";
        }
        int length = source.remaining();
        if (offset < 0 || offset + length > size) {
            return "Tried to write " + length + " bytes at offset " + offset
                    + " into a " + size + " byte buffer.";
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer pData = stack.mallocPointer(1);
            int result = VK10.vkMapMemory(device.device(), memory.handle(), 0, size, 0, pData);
            if (result != VK10.VK_SUCCESS) {
                return "vkMapMemory failed: " + VulkanResult.describe(result);
            }
            ByteBuffer mapped = pData.getByteBuffer(0, (int) Math.min(size, Integer.MAX_VALUE));
            mapped.position((int) offset);
            mapped.put(source);
            if (!memory.hostCoherent()) {
                flushOrInvalidate(stack, offset + length, true);
            }
            VK10.vkUnmapMemory(device.device(), memory.handle());
        }
        return null;
    }

    /**
     * Copy data out of the buffer.
     *
     * @param destination receives the data; its remaining capacity is the limit
     * @return null on success, or the reason it failed
     */
    public String read(ByteBuffer destination) {
        if (!memory.hostVisible()) {
            return "Buffer memory is not host-visible; download through a staging buffer.";
        }
        int length = destination.remaining();
        if (length > size) {
            return "Tried to read " + length + " bytes from a " + size + " byte buffer.";
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer pData = stack.mallocPointer(1);
            int result = VK10.vkMapMemory(device.device(), memory.handle(), 0, size, 0, pData);
            if (result != VK10.VK_SUCCESS) {
                return "vkMapMemory failed: " + VulkanResult.describe(result);
            }

            if (!memory.hostCoherent()) {
                // Before reading, not after: the point is to discard whatever
                // the CPU cache is holding and fetch what the GPU wrote.
                flushOrInvalidate(stack, length, false);
            }

            ByteBuffer mapped = pData.getByteBuffer(0, (int) Math.min(size, Integer.MAX_VALUE));
            mapped.limit(length);
            destination.put(mapped);

            VK10.vkUnmapMemory(device.device(), memory.handle());
        }
        return null;
    }

    @Override
    public void close() {
        if (handle != VK10.VK_NULL_HANDLE) {
            VK10.vkDestroyBuffer(device.device(), handle, null);
        }
        allocator.free(memory);
    }

    /**
     * Flush written data out, or invalidate cached data before reading.
     *
     * @param flush true to flush, false to invalidate
     */
    private void flushOrInvalidate(MemoryStack stack, long length, boolean flush) {
        VkMappedMemoryRange.Buffer range = VkMappedMemoryRange.calloc(1, stack);
        range.get(0)
                .sType(VK10.VK_STRUCTURE_TYPE_MAPPED_MEMORY_RANGE)
                .memory(memory.handle())
                .offset(0)
                .size(allocator.alignUp(length, memory.size()));

        int result = flush
                ? VK10.vkFlushMappedMemoryRanges(device.device(), range)
                : VK10.vkInvalidateMappedMemoryRanges(device.device(), range);
        if (result != VK10.VK_SUCCESS) {
            LOGGER.warn("{} of mapped memory failed: {}",
                    flush ? "Flush" : "Invalidate", VulkanResult.describe(result));
        }
    }
}
