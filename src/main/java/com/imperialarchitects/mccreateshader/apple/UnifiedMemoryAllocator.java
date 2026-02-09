package com.imperialarchitects.mccreateshader.apple;

import com.imperialarchitects.mccreateshader.config.MccsConfig;
import com.imperialarchitects.mccreateshader.core.GLCapabilities;
import com.imperialarchitects.mccreateshader.core.PlatformDetector;
import com.mojang.logging.LogUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL30;
import org.slf4j.Logger;

import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Optimized buffer management for Apple Silicon's unified memory architecture.
 *
 * Apple Silicon uses unified memory where CPU and GPU share the same physical
 * memory. Traditional discrete GPU architectures require explicit CPU→GPU copies,
 * but on unified memory, the GPU can potentially access CPU-side data directly.
 *
 * Since macOS OpenGL 4.1 doesn't support ARB_buffer_storage (persistent mapping),
 * we optimize within GL 4.1 constraints:
 *
 * 1. Buffer orphaning (glBufferData with null):
 *    - Tells the driver the old buffer contents can be discarded
 *    - On unified memory, the driver avoids creating a shadow copy
 *    - Followed by glBufferSubData or glMapBufferRange for new data
 *
 * 2. Mapped buffer writes (glMapBufferRange):
 *    - GL_MAP_WRITE_BIT | GL_MAP_INVALIDATE_BUFFER_BIT
 *    - On unified memory, this often returns a pointer to GPU-visible memory
 *    - Avoids the intermediate CPU copy that glBufferSubData requires
 *
 * 3. Triple-buffering for streaming data:
 *    - Rotate between 3 buffers to avoid pipeline stalls
 *    - While GPU reads buffer N, CPU writes to buffer N+1
 *    - Eliminates implicit synchronization on buffer update
 *
 * 4. Usage hint optimization:
 *    - GL_STREAM_DRAW for per-frame data (particle, LOD)
 *    - GL_DYNAMIC_DRAW for frequently updated data (chunk sections)
 *    - GL_STATIC_DRAW for rarely changed data (cached geometry)
 *
 * Fallback: On non-Apple platforms or when disabled, uses standard glBufferSubData.
 */
public final class UnifiedMemoryAllocator {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final UnifiedMemoryAllocator INSTANCE = new UnifiedMemoryAllocator();

    /** Whether unified memory optimization is active. */
    private boolean active = false;

    /** Triple-buffer pool for streaming data. */
    private int[] streamBuffers;
    private int[] streamBufferCapacities;
    private int currentStreamIndex = 0;
    private static final int STREAM_BUFFER_COUNT = 3;

    /** Statistics. */
    private final AtomicLong bytesUploaded = new AtomicLong(0);
    private final AtomicLong bytesMapped = new AtomicLong(0);
    private final AtomicInteger orphanCount = new AtomicInteger(0);
    private final AtomicInteger mapCount = new AtomicInteger(0);
    private final AtomicInteger subDataCount = new AtomicInteger(0);

    private boolean initialized = false;

    private UnifiedMemoryAllocator() {}

    public static UnifiedMemoryAllocator getInstance() {
        return INSTANCE;
    }

    /**
     * Initialize the unified memory allocator. Must be called on render thread.
     */
    public void initialize() {
        active = PlatformDetector.isAppleSilicon()
                && MccsConfig.APPLE_SILICON.enableUnifiedMemoryOptimization.get();

        if (active) {
            initStreamBuffers();
            LOGGER.info("Unified memory allocator enabled for Apple Silicon");
        }

        initialized = true;
    }

    /**
     * Create the triple-buffer pool for streaming data.
     */
    private void initStreamBuffers() {
        streamBuffers = new int[STREAM_BUFFER_COUNT];
        streamBufferCapacities = new int[STREAM_BUFFER_COUNT];

        for (int i = 0; i < STREAM_BUFFER_COUNT; i++) {
            streamBuffers[i] = GL15.glGenBuffers();
            streamBufferCapacities[i] = 0;
        }
    }

    /**
     * Upload data to a buffer using the optimal strategy for this platform.
     *
     * On Apple Silicon unified memory:
     *   Uses buffer orphaning + glMapBufferRange for zero-copy writes.
     *
     * On other platforms:
     *   Uses standard glBufferSubData.
     *
     * @param target GL buffer target (GL_ARRAY_BUFFER, etc.)
     * @param bufferId the GL buffer ID
     * @param capacity current buffer capacity (for orphaning decision)
     * @param data the data to upload
     * @param usageHint GL usage hint (GL_STREAM_DRAW, GL_DYNAMIC_DRAW, etc.)
     */
    public void uploadOptimal(int target, int bufferId, int capacity,
                               ByteBuffer data, int usageHint) {
        int dataSize = data.remaining();
        bytesUploaded.addAndGet(dataSize);

        GL15.glBindBuffer(target, bufferId);

        if (active && dataSize > 4096) {
            // Unified memory path: orphan + map for large uploads
            uploadMapped(target, capacity, data, dataSize, usageHint);
        } else {
            // Standard path: glBufferSubData
            if (dataSize > capacity) {
                GL15.glBufferData(target, dataSize, usageHint);
            }
            GL15.glBufferSubData(target, 0, data);
            subDataCount.incrementAndGet();
        }
    }

    /**
     * Upload using buffer orphaning + mapped write.
     * This is optimal on unified memory because:
     * - Orphaning tells the driver old contents are discardable
     * - glMapBufferRange can return a direct pointer to GPU-visible memory
     * - No intermediate CPU-side copy is needed
     */
    private void uploadMapped(int target, int capacity, ByteBuffer data,
                               int dataSize, int usageHint) {
        // Orphan the buffer (allocate new storage, discard old)
        GL15.glBufferData(target, Math.max(dataSize, capacity), usageHint);
        orphanCount.incrementAndGet();

        // Map the buffer for writing
        ByteBuffer mapped = GL30.glMapBufferRange(target, 0, dataSize,
                GL30.GL_MAP_WRITE_BIT | GL30.GL_MAP_INVALIDATE_BUFFER_BIT);

        if (mapped != null) {
            mapped.put(data);
            GL15.glUnmapBuffer(target);
            mapCount.incrementAndGet();
            bytesMapped.addAndGet(dataSize);
        } else {
            // Fallback: direct upload
            GL15.glBufferSubData(target, 0, data);
            subDataCount.incrementAndGet();
        }
    }

    /**
     * Get the next stream buffer for per-frame streaming data.
     * Rotates through a triple-buffer pool to avoid GPU pipeline stalls.
     *
     * Usage:
     *   int buf = getNextStreamBuffer(GL_ARRAY_BUFFER, requiredSize);
     *   // GL buffer is now bound to target
     *   // Upload data with uploadOptimal or glBufferSubData
     *
     * @param target GL buffer target
     * @param requiredSize minimum buffer size needed
     * @return the GL buffer ID (already bound to target)
     */
    public int getNextStreamBuffer(int target, int requiredSize) {
        if (!active || streamBuffers == null) {
            // Non-unified: create a standalone buffer
            int buf = GL15.glGenBuffers();
            GL15.glBindBuffer(target, buf);
            GL15.glBufferData(target, requiredSize, GL15.GL_STREAM_DRAW);
            return buf;
        }

        currentStreamIndex = (currentStreamIndex + 1) % STREAM_BUFFER_COUNT;
        int buf = streamBuffers[currentStreamIndex];
        GL15.glBindBuffer(target, buf);

        // Grow if needed
        if (requiredSize > streamBufferCapacities[currentStreamIndex]) {
            int newCapacity = Math.max(requiredSize, streamBufferCapacities[currentStreamIndex] * 2);
            newCapacity = Math.max(newCapacity, 1024 * 1024); // 1MB minimum
            GL15.glBufferData(target, newCapacity, GL15.GL_STREAM_DRAW);
            streamBufferCapacities[currentStreamIndex] = newCapacity;
        } else {
            // Orphan existing buffer (let GPU finish reading old data)
            GL15.glBufferData(target, streamBufferCapacities[currentStreamIndex],
                    GL15.GL_STREAM_DRAW);
        }

        return buf;
    }

    /**
     * Create a buffer with the optimal usage hint for this platform.
     *
     * @param target GL buffer target
     * @param size buffer size in bytes
     * @param frequency how often the data changes
     * @return the GL buffer ID
     */
    public int createBuffer(int target, int size, UpdateFrequency frequency) {
        int buf = GL15.glGenBuffers();
        GL15.glBindBuffer(target, buf);
        GL15.glBufferData(target, size, frequency.getGlUsage(active));
        GL15.glBindBuffer(target, 0);
        return buf;
    }

    /**
     * Dispose all managed resources.
     */
    public void dispose() {
        if (streamBuffers != null) {
            for (int buf : streamBuffers) {
                if (buf != 0) GL15.glDeleteBuffers(buf);
            }
            streamBuffers = null;
            streamBufferCapacities = null;
        }

        initialized = false;
        active = false;
    }

    /**
     * Log performance statistics.
     */
    public void logStats() {
        if (!initialized) return;

        long totalMB = bytesUploaded.get() / (1024 * 1024);
        long mappedMB = bytesMapped.get() / (1024 * 1024);

        LOGGER.debug("UnifiedMemory stats: uploaded={}MB, mapped={}MB, orphans={}, maps={}, subData={}",
                totalMB, mappedMB, orphanCount.get(), mapCount.get(), subDataCount.get());
    }

    /**
     * Reset per-frame statistics.
     */
    public void resetFrameStats() {
        // Frame-level stats could be tracked here if needed
    }

    public boolean isActive() { return active; }
    public boolean isInitialized() { return initialized; }
    public long getBytesUploaded() { return bytesUploaded.get(); }
    public long getBytesMapped() { return bytesMapped.get(); }

    /**
     * Buffer update frequency categories, mapped to optimal GL usage hints.
     */
    public enum UpdateFrequency {
        /** Data set once, never changed (terrain geometry cache). */
        STATIC {
            @Override
            int getGlUsage(boolean unifiedMemory) {
                return GL15.GL_STATIC_DRAW;
            }
        },
        /** Data updated occasionally (chunk section rebuilds). */
        DYNAMIC {
            @Override
            int getGlUsage(boolean unifiedMemory) {
                return GL15.GL_DYNAMIC_DRAW;
            }
        },
        /** Data replaced every frame (particles, LOD, per-frame uniforms). */
        STREAM {
            @Override
            int getGlUsage(boolean unifiedMemory) {
                return GL15.GL_STREAM_DRAW;
            }
        };

        abstract int getGlUsage(boolean unifiedMemory);
    }
}
