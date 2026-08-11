package com.novacraftshader.core;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkMemoryAllocateInfo;
import org.lwjgl.vulkan.VkMemoryRequirements;
import org.lwjgl.vulkan.VkPhysicalDeviceMemoryProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.LongBuffer;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Device memory allocation, one {@code vkAllocateMemory} per request.
 *
 * <p>Deliberately not a suballocator yet. The plan calls for one, but
 * correctness comes first and a naive allocator is easy to reason about while
 * the layers above it are still being written. What it does have is the part
 * that is painful to add later: every live allocation is tracked, so a leak is
 * a number at shutdown rather than a mystery.
 *
 * <p>Note the allocation count limit. Implementations advertise
 * {@code maxMemoryAllocationCount} and it can be as low as 4096, which a
 * one-allocation-per-buffer scheme reaches sooner than a suballocator would.
 */
public final class DeviceMemory implements AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(DeviceMemory.class);

    private final LogicalDevice device;
    private final VkPhysicalDeviceMemoryProperties properties;
    private final long nonCoherentAtomSize;
    private final long allocationLimit;

    private final Map<Long, Allocation> live = new ConcurrentHashMap<>();
    private final AtomicLong totalAllocated = new AtomicLong();
    private final AtomicLong peakAllocated = new AtomicLong();

    public DeviceMemory(LogicalDevice device) {
        this.device = device;
        this.properties = device.memoryProperties();
        this.nonCoherentAtomSize = device.info().limits()
                .getOrDefault("nonCoherentAtomSize", 1L);
        this.allocationLimit = device.info().limits()
                .getOrDefault("maxMemoryAllocationCount", Long.MAX_VALUE);
    }

    /**
     * What a buffer is for, which decides where its memory comes from.
     */
    public enum Use {
        /** Fastest for the GPU, not reachable from the CPU. */
        DEVICE_LOCAL(VK10.VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT, 0),
        /** CPU writes, GPU reads. Staging buffers. */
        HOST_UPLOAD(VK10.VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT,
                VK10.VK_MEMORY_PROPERTY_HOST_COHERENT_BIT),
        /** GPU writes, CPU reads. Cached, so reading back is not glacial. */
        HOST_READBACK(VK10.VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT,
                VK10.VK_MEMORY_PROPERTY_HOST_COHERENT_BIT
                        | VK10.VK_MEMORY_PROPERTY_HOST_CACHED_BIT);

        final int required;
        final int preferred;

        Use(int required, int preferred) {
            this.required = required;
            this.preferred = preferred;
        }
    }

    /**
     * A block of device memory.
     *
     * @param handle        the {@code VkDeviceMemory}
     * @param size          bytes allocated
     * @param typeIndex     the memory type it came from
     * @param hostVisible   whether it can be mapped
     * @param hostCoherent  whether writes are visible without an explicit flush
     */
    public record Allocation(long handle, long size, int typeIndex,
                             boolean hostVisible, boolean hostCoherent) {
    }

    /**
     * Allocate memory satisfying a resource's requirements.
     *
     * @param requirements from {@code vkGetBufferMemoryRequirements}
     * @param use          what the memory is for
     * @return the allocation, or null if none could be made
     */
    public Allocation allocate(VkMemoryRequirements requirements, Use use) {
        if (live.size() >= allocationLimit) {
            LOGGER.error("Refusing to allocate: already at the device limit of {} allocations. "
                    + "This needs a suballocator, not a bigger limit.", allocationLimit);
            return null;
        }

        int typeIndex = findMemoryType(requirements.memoryTypeBits(), use);
        if (typeIndex < 0) {
            LOGGER.error("No memory type satisfies {} for typeBits 0x{}",
                    use, Integer.toHexString(requirements.memoryTypeBits()));
            return null;
        }

        int flags = properties.memoryTypes(typeIndex).propertyFlags();

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkMemoryAllocateInfo allocateInfo = VkMemoryAllocateInfo.calloc(stack)
                    .sType(VK10.VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO)
                    .allocationSize(requirements.size())
                    .memoryTypeIndex(typeIndex);

            LongBuffer pMemory = stack.mallocLong(1);
            int result = VK10.vkAllocateMemory(device.device(), allocateInfo, null, pMemory);
            if (result != VK10.VK_SUCCESS) {
                LOGGER.error("vkAllocateMemory failed for {} bytes: {}",
                        requirements.size(), VulkanResult.describe(result));
                return null;
            }

            Allocation allocation = new Allocation(
                    pMemory.get(0),
                    requirements.size(),
                    typeIndex,
                    (flags & VK10.VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT) != 0,
                    (flags & VK10.VK_MEMORY_PROPERTY_HOST_COHERENT_BIT) != 0);

            live.put(allocation.handle(), allocation);
            long total = totalAllocated.addAndGet(allocation.size());
            peakAllocated.accumulateAndGet(total, Math::max);
            return allocation;
        }
    }

    /** Release an allocation. Safe to call with null. */
    public void free(Allocation allocation) {
        if (allocation == null) {
            return;
        }
        if (live.remove(allocation.handle()) == null) {
            LOGGER.warn("Double free of device memory 0x{}",
                    Long.toHexString(allocation.handle()));
            return;
        }
        totalAllocated.addAndGet(-allocation.size());
        VK10.vkFreeMemory(device.device(), allocation.handle(), null);
    }

    /**
     * Round a mapped range to the granularity a flush needs.
     *
     * <p>{@code vkFlushMappedMemoryRanges} requires offsets and sizes to be
     * multiples of {@code nonCoherentAtomSize}. Getting this wrong is a
     * validation error on desktop and silently wrong data elsewhere.
     */
    public long alignDown(long offset) {
        return offset - (offset % nonCoherentAtomSize);
    }

    /** Round a size up to the flush granularity, clamped to the allocation. */
    public long alignUp(long size, long limit) {
        long remainder = size % nonCoherentAtomSize;
        long aligned = remainder == 0 ? size : size + (nonCoherentAtomSize - remainder);
        return Math.min(aligned, limit);
    }

    /** Bytes currently allocated. */
    public long allocatedBytes() {
        return totalAllocated.get();
    }

    /** The most bytes allocated at once during this session. */
    public long peakBytes() {
        return peakAllocated.get();
    }

    /** Number of allocations that have not been freed. */
    public int liveAllocations() {
        return live.size();
    }

    /**
     * Free anything still outstanding and report it.
     *
     * <p>A leak here means a resource was not closed. Reporting it loudly is
     * the whole point of tracking; freeing it anyway keeps shutdown clean.
     */
    @Override
    public void close() {
        if (!live.isEmpty()) {
            LOGGER.error("{} device memory allocation(s) leaked, {} bytes total. "
                            + "Every GpuBuffer must be closed by its owner.",
                    live.size(), totalAllocated.get());
            for (Allocation allocation : live.values()) {
                VK10.vkFreeMemory(device.device(), allocation.handle(), null);
            }
            live.clear();
            totalAllocated.set(0);
        }
    }

    private int findMemoryType(int typeBits, Use use) {
        // Two passes: take a type with the preferred flags if one exists,
        // otherwise settle for one that merely meets the requirement.
        int fallback = -1;
        for (int i = 0; i < properties.memoryTypeCount(); i++) {
            if ((typeBits & (1 << i)) == 0) {
                continue;
            }
            int flags = properties.memoryTypes(i).propertyFlags();
            if ((flags & use.required) != use.required) {
                continue;
            }
            if ((flags & use.preferred) == use.preferred) {
                return i;
            }
            if (fallback < 0) {
                fallback = i;
            }
        }
        return fallback;
    }
}
