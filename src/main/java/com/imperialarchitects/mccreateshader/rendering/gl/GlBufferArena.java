package com.imperialarchitects.mccreateshader.rendering.gl;

import com.mojang.logging.LogUtils;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL31;
import org.slf4j.Logger;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * GPU buffer segment allocator for terrain vertex data.
 * Manages a large VBO and sub-allocates regions for individual chunk sections.
 *
 * Benefits over per-section VBOs:
 * - Reduces GL object count (one VBO per region instead of per-section)
 * - Enables multi-draw commands (single draw call for entire region)
 * - Reduces buffer bind/unbind overhead
 *
 * Uses a simple free-list allocator with compaction support.
 * Allocations are aligned to 64 bytes for optimal GPU cache line usage.
 */
public final class GlBufferArena {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** Alignment for allocations (GPU cache line). */
    private static final int ALIGNMENT = 64;

    /** The OpenGL buffer object. */
    private int bufferId;

    /** Total capacity in bytes. */
    private int capacity;

    /** Current usage in bytes. */
    private int usedBytes;

    /** Free segments sorted by offset. */
    private final List<Segment> freeList = new ArrayList<>();

    /** Active allocations. */
    private final List<Allocation> allocations = new ArrayList<>();

    /** Whether the buffer has been disposed. */
    private boolean disposed = false;

    /**
     * Create a new buffer arena with the given initial capacity.
     * Must be called on the render thread.
     *
     * @param initialCapacity initial buffer size in bytes
     */
    public GlBufferArena(int initialCapacity) {
        this.capacity = alignUp(initialCapacity);
        this.bufferId = GL15.glGenBuffers();
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, bufferId);
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, this.capacity, GL15.GL_DYNAMIC_DRAW);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);

        freeList.add(new Segment(0, this.capacity));
        usedBytes = 0;

        LOGGER.debug("GlBufferArena created: id={}, capacity={}MB",
                bufferId, this.capacity / (1024 * 1024));
    }

    /**
     * Allocate a segment in the buffer.
     *
     * @param size required size in bytes
     * @return allocation handle, or null if no space available
     */
    public Allocation allocate(int size) {
        if (disposed) return null;
        int alignedSize = alignUp(size);

        // First-fit search
        for (int i = 0; i < freeList.size(); i++) {
            Segment seg = freeList.get(i);
            if (seg.size >= alignedSize) {
                int offset = seg.offset;

                if (seg.size == alignedSize) {
                    freeList.remove(i);
                } else {
                    freeList.set(i, new Segment(seg.offset + alignedSize, seg.size - alignedSize));
                }

                Allocation alloc = new Allocation(offset, alignedSize, size);
                allocations.add(alloc);
                usedBytes += alignedSize;
                return alloc;
            }
        }

        // No space - try to grow
        if (grow(alignedSize)) {
            return allocate(size);
        }

        LOGGER.warn("GlBufferArena: allocation failed for {} bytes (capacity={}, used={})",
                size, capacity, usedBytes);
        return null;
    }

    /**
     * Free a previously allocated segment.
     */
    public void free(Allocation alloc) {
        if (disposed || alloc == null) return;

        allocations.remove(alloc);
        usedBytes -= alloc.alignedSize;

        // Insert into free list maintaining sorted order
        Segment freed = new Segment(alloc.offset, alloc.alignedSize);
        int insertIdx = 0;
        for (int i = 0; i < freeList.size(); i++) {
            if (freeList.get(i).offset > freed.offset) {
                break;
            }
            insertIdx = i + 1;
        }
        freeList.add(insertIdx, freed);

        // Merge adjacent free segments
        mergeAdjacentFree();
    }

    /**
     * Upload data to an allocation.
     * Must be called on the render thread.
     */
    public void upload(Allocation alloc, ByteBuffer data) {
        if (disposed || alloc == null) return;

        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, bufferId);
        GL15.glBufferSubData(GL15.GL_ARRAY_BUFFER, alloc.offset, data);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
    }

    /**
     * Bind this arena's buffer.
     */
    public void bind() {
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, bufferId);
    }

    /**
     * Unbind.
     */
    public void unbind() {
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
    }

    /**
     * Grow the buffer to accommodate at least additionalBytes more.
     */
    private boolean grow(int additionalBytes) {
        int newCapacity = Math.max(capacity * 2, capacity + alignUp(additionalBytes));
        if (newCapacity > 512 * 1024 * 1024) {
            // Safety limit: 512MB
            LOGGER.warn("GlBufferArena: refusing to grow beyond 512MB");
            return false;
        }

        LOGGER.debug("GlBufferArena: growing from {}MB to {}MB",
                capacity / (1024 * 1024), newCapacity / (1024 * 1024));

        // Create new buffer and copy data
        int newBuffer = GL15.glGenBuffers();
        GL15.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, newBuffer);
        GL15.glBufferData(GL31.GL_COPY_WRITE_BUFFER, newCapacity, GL15.GL_DYNAMIC_DRAW);

        if (usedBytes > 0) {
            GL15.glBindBuffer(GL31.GL_COPY_READ_BUFFER, bufferId);
            GL31.glCopyBufferSubData(
                    GL31.GL_COPY_READ_BUFFER, GL31.GL_COPY_WRITE_BUFFER,
                    0, 0, capacity);
            GL15.glBindBuffer(GL31.GL_COPY_READ_BUFFER, 0);
        }

        GL15.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, 0);
        GL15.glDeleteBuffers(bufferId);

        // Add the new space to free list
        freeList.add(new Segment(capacity, newCapacity - capacity));
        mergeAdjacentFree();

        bufferId = newBuffer;
        capacity = newCapacity;
        return true;
    }

    /**
     * Merge adjacent free segments in the free list.
     */
    private void mergeAdjacentFree() {
        for (int i = freeList.size() - 2; i >= 0; i--) {
            Segment a = freeList.get(i);
            Segment b = freeList.get(i + 1);
            if (a.offset + a.size == b.offset) {
                freeList.set(i, new Segment(a.offset, a.size + b.size));
                freeList.remove(i + 1);
            }
        }
    }

    /**
     * Dispose this arena and its GL buffer.
     */
    public void dispose() {
        if (disposed) return;
        disposed = true;

        if (bufferId != 0) {
            GL15.glDeleteBuffers(bufferId);
            bufferId = 0;
        }
        freeList.clear();
        allocations.clear();
        usedBytes = 0;
    }

    private static int alignUp(int value) {
        return (value + ALIGNMENT - 1) & ~(ALIGNMENT - 1);
    }

    // Getters
    public int getBufferId() { return bufferId; }
    public int getCapacity() { return capacity; }
    public int getUsedBytes() { return usedBytes; }
    public int getFreeBytes() { return capacity - usedBytes; }
    public float getUtilization() { return capacity > 0 ? (float) usedBytes / capacity : 0; }
    public int getAllocationCount() { return allocations.size(); }
    public boolean isDisposed() { return disposed; }

    /**
     * Represents a free segment in the buffer.
     */
    private record Segment(int offset, int size) {}

    /**
     * Represents an allocation in the buffer arena.
     */
    public static final class Allocation {
        public final int offset;
        public final int alignedSize;
        public final int requestedSize;

        Allocation(int offset, int alignedSize, int requestedSize) {
            this.offset = offset;
            this.alignedSize = alignedSize;
            this.requestedSize = requestedSize;
        }
    }
}
