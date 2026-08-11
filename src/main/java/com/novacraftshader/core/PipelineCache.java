package com.novacraftshader.core;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkPipelineCacheCreateInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * A {@code VkPipelineCache} that survives restarts.
 *
 * <p>Compiling a pipeline means handing SPIR-V to the driver, which turns it
 * into machine code. That work is repeated on every launch unless the driver is
 * given somewhere to keep the result. The visible symptom of not doing it is a
 * stutter the first time each shader is used.
 *
 * <p>Safety of reusing the file across machines is the driver's problem, not
 * ours: the cache blob starts with a header carrying the vendor, device and
 * driver version plus a UUID, and {@code vkCreatePipelineCache} ignores data
 * that does not match. Handing it a file from a different GPU wastes a read and
 * nothing more. The header is checked here as well so the log says what
 * happened rather than leaving a silent miss.
 */
public final class PipelineCache implements AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(PipelineCache.class);

    /** Header length, and the offsets within it, from the Vulkan specification. */
    private static final int HEADER_BYTES = 32;
    private static final int OFFSET_VENDOR_ID = 8;
    private static final int OFFSET_DEVICE_ID = 12;
    private static final int OFFSET_UUID = 16;

    private final LogicalDevice device;
    private final Path file;
    private final long handle;
    private final boolean loadedFromDisk;
    private final long loadedBytes;

    private PipelineCache(LogicalDevice device, Path file, long handle,
                          boolean loadedFromDisk, long loadedBytes) {
        this.device = device;
        this.file = file;
        this.handle = handle;
        this.loadedFromDisk = loadedFromDisk;
        this.loadedBytes = loadedBytes;
    }

    /**
     * Open a cache, seeding it from disk when there is something usable there.
     *
     * @param device the device the cache belongs to
     * @param file   where it is kept, or null to keep it in memory only
     * @return the cache, or null if one could not be created
     */
    public static PipelineCache open(LogicalDevice device, Path file) {
        byte[] existing = file == null ? null : readUsable(file, device.info());

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPipelineCacheCreateInfo createInfo = VkPipelineCacheCreateInfo.calloc(stack)
                    .sType(VK10.VK_STRUCTURE_TYPE_PIPELINE_CACHE_CREATE_INFO);

            ByteBuffer seed = null;
            if (existing != null) {
                seed = stack.malloc(existing.length);
                seed.put(existing).flip();
                createInfo.pInitialData(seed);
            }

            java.nio.LongBuffer pCache = stack.mallocLong(1);
            int result = VK10.vkCreatePipelineCache(device.device(), createInfo, null, pCache);
            if (result != VK10.VK_SUCCESS) {
                LOGGER.warn("vkCreatePipelineCache failed: {}. Pipelines will be compiled "
                        + "from scratch every launch.", VulkanResult.describe(result));
                return null;
            }

            if (existing != null) {
                LOGGER.info("Pipeline cache seeded with {} bytes from {}",
                        existing.length, file);
            }
            return new PipelineCache(device, file, pCache.get(0),
                    existing != null, existing == null ? 0 : existing.length);
        }
    }

    /** The handle to pass to pipeline creation. */
    public long handle() {
        return handle;
    }

    /** Whether this launch started from a saved cache. */
    public boolean loadedFromDisk() {
        return loadedFromDisk;
    }

    /** Bytes read from disk at startup. */
    public long loadedBytes() {
        return loadedBytes;
    }

    /**
     * Write the cache out.
     *
     * @return bytes written, or -1 if it could not be saved
     */
    public long save() {
        if (file == null) {
            return -1;
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer size = stack.mallocPointer(1);
            int result = VK10.vkGetPipelineCacheData(device.device(), handle, size, null);
            if (result != VK10.VK_SUCCESS) {
                LOGGER.warn("Could not size the pipeline cache: {}",
                        VulkanResult.describe(result));
                return -1;
            }

            long bytes = size.get(0);
            if (bytes == 0) {
                return 0;
            }

            ByteBuffer data = MemoryUtil.memAlloc((int) bytes);
            try {
                result = VK10.vkGetPipelineCacheData(device.device(), handle, size, data);
                if (result != VK10.VK_SUCCESS) {
                    LOGGER.warn("Could not read the pipeline cache: {}",
                            VulkanResult.describe(result));
                    return -1;
                }

                byte[] copy = new byte[(int) bytes];
                data.get(copy);

                Files.createDirectories(file.toAbsolutePath().getParent());
                // Write beside the target and move into place, so an interrupted
                // save cannot leave a truncated cache for the next launch to read.
                Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
                Files.write(temporary, copy);
                Files.move(temporary, file,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);

                LOGGER.info("Pipeline cache saved: {} bytes to {}", bytes, file);
                return bytes;

            } finally {
                MemoryUtil.memFree(data);
            }
        } catch (IOException e) {
            LOGGER.warn("Could not write the pipeline cache to {}: {}", file, e.toString());
            return -1;
        }
    }

    @Override
    public void close() {
        save();
        if (handle != VK10.VK_NULL_HANDLE) {
            VK10.vkDestroyPipelineCache(device.device(), handle, null);
        }
    }

    /**
     * Read a cache file, returning it only if it belongs to this device.
     *
     * <p>The driver would reject a foreign blob on its own. Checking here means
     * the log can say the cache was from another GPU, rather than the cache
     * silently never helping.
     */
    private static byte[] readUsable(Path file, PhysicalDeviceInfo info) {
        if (!Files.isRegularFile(file)) {
            return null;
        }

        byte[] data;
        try {
            data = Files.readAllBytes(file);
        } catch (IOException e) {
            LOGGER.warn("Could not read the pipeline cache at {}: {}", file, e.toString());
            return null;
        }

        if (data.length < HEADER_BYTES) {
            LOGGER.info("Pipeline cache at {} is too short to be valid; ignoring it.", file);
            return null;
        }

        ByteBuffer header = ByteBuffer.wrap(data).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        String vendor = String.format("0x%04X", header.getInt(OFFSET_VENDOR_ID));
        String deviceId = String.format("0x%04X", header.getInt(OFFSET_DEVICE_ID));

        if (!vendor.equals(info.vendorId()) || !deviceId.equals(info.deviceId())) {
            LOGGER.info("Pipeline cache at {} is for vendor {} device {}, but this is {} {}. "
                            + "Starting a fresh cache.",
                    file, vendor, deviceId, info.vendorId(), info.deviceId());
            return null;
        }

        // The UUID also has to match, and only the driver knows its own. Pass
        // the data on and let vkCreatePipelineCache have the final say.
        LOGGER.debug("Pipeline cache header matches this device (UUID at offset {})",
                OFFSET_UUID);
        return data;
    }
}
