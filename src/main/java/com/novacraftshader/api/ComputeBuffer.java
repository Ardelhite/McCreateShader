package com.novacraftshader.api;

import com.novacraftshader.core.CommandPool;
import com.novacraftshader.core.DeviceMemory;
import com.novacraftshader.core.GpuBuffer;
import com.novacraftshader.core.LogicalDevice;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkBufferCopy;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * A block of GPU memory a compute shader can read and write.
 *
 * <p>Device-local, with staging handled underneath. Callers hand over ordinary
 * Java arrays or byte buffers and never see a staging buffer, a memory type or
 * a flush -- which is the point, because those are precisely the details that
 * are easy to get subtly wrong and hard to notice.
 *
 * <p>Each transfer is its own submission, waited on before returning. Simple
 * and correct; batching several transfers and a dispatch into one submission is
 * a later optimisation, and not one to make before there is something to
 * measure.
 *
 * <p>Not thread-safe. A buffer belongs to the session that made it.
 */
public final class ComputeBuffer implements AutoCloseable {

    private final ComputeSession session;
    private final LogicalDevice device;
    private final CommandPool commands;
    private final GpuBuffer storage;
    private final long bytes;

    private boolean closed;

    /**
     * Dispatches that have bound this buffer and not yet been closed.
     *
     * <p>Destroying a buffer a descriptor set still points at is undefined
     * behaviour. Validation calls it VUID-vkDestroyBuffer-buffer-00922; with
     * no layer present it is silent, which is how it survived on macOS.
     */
    private final java.util.concurrent.atomic.AtomicInteger inFlight =
            new java.util.concurrent.atomic.AtomicInteger();

    ComputeBuffer(ComputeSession session, LogicalDevice device, DeviceMemory allocator,
                  CommandPool commands, long bytes) {
        this.session = session;
        this.device = device;
        this.commands = commands;
        this.bytes = bytes;

        this.storage = GpuBuffer.create(device, allocator, bytes,
                VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT
                        | VK10.VK_BUFFER_USAGE_TRANSFER_SRC_BIT
                        | VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT,
                DeviceMemory.Use.DEVICE_LOCAL);

        if (storage == null) {
            throw new ComputeException("Could not allocate a " + bytes + " byte buffer. "
                    + "The device reported " + allocator.allocatedBytes()
                    + " bytes already in use.");
        }
    }

    /** Size in bytes. */
    public long size() {
        return bytes;
    }

    /** Number of 32-bit floats this holds. */
    public int floatCount() {
        return (int) (bytes / Float.BYTES);
    }

    /** Copy floats in, replacing the contents. */
    public void write(float[] values) {
        requireOpen();
        checkLength((long) values.length * Float.BYTES);

        ByteBuffer data = MemoryUtil.memAlloc(values.length * Float.BYTES)
                .order(ByteOrder.nativeOrder());
        try {
            data.asFloatBuffer().put(values);
            write(data);
        } finally {
            MemoryUtil.memFree(data);
        }
    }

    /**
     * Copy bytes in, replacing the contents.
     *
     * @param data source; its remaining bytes must fit
     */
    public void write(ByteBuffer data) {
        requireOpen();
        long length = data.remaining();
        checkLength(length);

        try (GpuBuffer staging = staging(VK10.VK_BUFFER_USAGE_TRANSFER_SRC_BIT,
                DeviceMemory.Use.HOST_UPLOAD, length)) {
            String failure = staging.write(data);
            if (failure != null) {
                throw new ComputeException("Staging write failed: " + failure);
            }
            copy(staging, storage, length);
        }
    }

    /** Copy floats out. */
    public void read(float[] values) {
        requireOpen();
        long length = (long) values.length * Float.BYTES;
        checkLength(length);

        ByteBuffer data = MemoryUtil.memAlloc(values.length * Float.BYTES)
                .order(ByteOrder.nativeOrder());
        try {
            read(data);
            data.rewind();
            data.asFloatBuffer().get(values);
        } finally {
            MemoryUtil.memFree(data);
        }
    }

    /**
     * Copy bytes out.
     *
     * @param destination receives the data; its remaining capacity is the amount read
     */
    public void read(ByteBuffer destination) {
        requireOpen();
        long length = destination.remaining();
        checkLength(length);

        try (GpuBuffer staging = staging(VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT,
                DeviceMemory.Use.HOST_READBACK, length)) {
            copy(storage, staging, length);
            String failure = staging.read(destination);
            if (failure != null) {
                throw new ComputeException("Staging read failed: " + failure);
            }
        }
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        int pending = inFlight.get();
        if (pending > 0) {
            throw new ComputeException("This buffer is still bound by " + pending
                    + " dispatch(es) that have not been closed. Close the ComputeTask "
                    + "first, or await it. Destroying a buffer the GPU is still reading "
                    + "corrupts memory rather than failing cleanly.");
        }
        closed = true;
        session.forget(this);
        storage.close();
    }

    /** Called when a dispatch binds this buffer. */
    void retain() {
        requireOpen();
        inFlight.incrementAndGet();
    }

    /** Called when a dispatch that bound this buffer is closed. */
    void release() {
        inFlight.decrementAndGet();
    }

    /** Whether a dispatch still holds this buffer. */
    boolean isInFlight() {
        return inFlight.get() > 0;
    }

    /** The underlying buffer, for the session's own dispatch bookkeeping. */
    GpuBuffer storage() {
        return storage;
    }

    // ---- internals ----

    private GpuBuffer staging(int usage, DeviceMemory.Use use, long length) {
        GpuBuffer buffer = GpuBuffer.create(device, session.allocator(), length, usage, use);
        if (buffer == null) {
            throw new ComputeException("Could not allocate a " + length
                    + " byte staging buffer.");
        }
        return buffer;
    }

    private void copy(GpuBuffer from, GpuBuffer to, long length) {
        String failure = commands.submit(commandBuffer -> {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkBufferCopy.Buffer region = VkBufferCopy.calloc(1, stack);
                region.get(0).srcOffset(0).dstOffset(0).size(length);
                VK10.vkCmdCopyBuffer(commandBuffer, from.handle(), to.handle(), region);
            }
        });
        if (failure != null) {
            throw new ComputeException("Buffer transfer failed: " + failure);
        }
    }

    private void checkLength(long length) {
        if (length > bytes) {
            throw new ComputeException("Tried to transfer " + length
                    + " bytes with a buffer of " + bytes + " bytes.");
        }
    }

    private void requireOpen() {
        if (closed) {
            throw new ComputeException("This buffer has been closed.");
        }
    }
}
