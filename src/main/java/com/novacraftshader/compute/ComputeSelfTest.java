package com.novacraftshader.compute;

import com.novacraftshader.core.CommandPool;
import com.novacraftshader.core.ComputePipeline;
import com.novacraftshader.core.DeviceMemory;
import com.novacraftshader.core.GpuBuffer;
import com.novacraftshader.core.LogicalDevice;
import com.novacraftshader.core.ShaderCompiler;
import com.novacraftshader.core.VulkanContext;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkMemoryBarrier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Runs a compute shader and checks the answer against the CPU.
 *
 * <p>This is the Phase 1 completion criterion in executable form: the same
 * shader has to produce the same numbers on native Vulkan and on MoltenVK,
 * within tolerance, with no validation errors and without disturbing
 * Minecraft's own rendering.
 *
 * <p>A screenshot cannot tell you a compute result is wrong. Comparing against
 * a reference computed on the CPU can, which is why this exists before any of
 * the graphics work.
 */
public final class ComputeSelfTest {

    private static final Logger LOGGER = LoggerFactory.getLogger(ComputeSelfTest.class);

    private static final String SHADER_PATH = "/assets/novacraftshader/shaders/saxpy.comp";

    /** Elements per buffer. A million floats is 4 MiB each, three buffers. */
    private static final int ELEMENT_COUNT = 1 << 20;

    /** Must match {@code local_size_x} in the shader. */
    private static final int WORKGROUP_SIZE = 64;

    /** Push constants: one uint and one float. */
    private static final int PUSH_CONSTANT_SIZE = 8;

    private static final float SCALE = 3.0f;

    /**
     * Relative error allowed against the CPU reference.
     *
     * <p>Not zero. A GPU is free to contract {@code a * scale + b} into a fused
     * multiply-add, which rounds once where the CPU rounds twice. That is a
     * legitimate difference of a few units in the last place, not a bug.
     */
    private static final double TOLERANCE = 1e-5;

    private ComputeSelfTest() {}

    /**
     * The outcome of a run.
     *
     * @param passed           whether the results matched within tolerance
     * @param detail           what happened, in one line
     * @param deviceName       the GPU it ran on
     * @param elementCount     how many elements were computed
     * @param maxRelativeError the worst relative error seen
     * @param mismatches       how many elements were outside tolerance
     * @param durationMs       wall-clock time for upload, dispatch and readback
     * @param shaderCached     whether the shader came from the compile cache
     * @param leakedAllocations device memory allocations left over afterwards
     */
    public record Result(
            boolean passed,
            String detail,
            String deviceName,
            int elementCount,
            double maxRelativeError,
            int mismatches,
            long durationMs,
            boolean shaderCached,
            int leakedAllocations
    ) {

        static Result failure(String detail, String deviceName) {
            return new Result(false, detail, deviceName, 0, 0, 0, 0, false, 0);
        }
    }

    /**
     * Run the self-test.
     *
     * <p>Never throws: a machine without a usable device produces a failing
     * result, not an exception.
     */
    public static Result run(VulkanContext context) {
        if (context == null || context.selectedDevice() == null) {
            return Result.failure("No Vulkan device is available: "
                    + (context == null ? "no context" : context.detail()), "none");
        }

        LogicalDevice device = context.computeDevice();
        if (device == null || !device.isUsable()) {
            return Result.failure("No compute device: "
                    + (device == null ? "not created" : device.detail()),
                    context.selectedDevice().name());
        }

        String deviceName = device.info().name();
        String source = readShader();
        if (source == null) {
            return Result.failure("Could not read " + SHADER_PATH + " from the mod jar",
                    deviceName);
        }

        long started = System.nanoTime();
        List<AutoCloseable> resources = new ArrayList<>();

        DeviceMemory allocator = new DeviceMemory(device);
        // First in, so the reverse-order close releases it last. Closing it
        // through try-with-resources would run before the finally block that
        // closes the buffers it allocated, which reports them as leaked and
        // then frees them twice.
        resources.add(allocator);

        try {
            // The context owns the compiler, so its cache survives between
            // runs and a second call reports a hit rather than recompiling.
            ShaderCompiler compiler = context.shaderCompiler();
            if (compiler == null) {
                return Result.failure("shaderc could not be initialized", deviceName);
            }

            ShaderCompiler.Result compiled = compiler.compile(
                    source, Shaderc.shaderc_compute_shader, "saxpy.comp", "main");
            if (!compiled.isSuccess()) {
                return Result.failure(compiled.error(), deviceName);
            }

            long module = compiler.createModule(device, compiled.spirv());
            if (module == VK10.VK_NULL_HANDLE) {
                return Result.failure("Shader module creation failed", deviceName);
            }

            // The pipeline takes ownership of the module from here.
            ComputePipeline pipeline = ComputePipeline.create(
                    device, module, compiled.spirv(), 3, PUSH_CONSTANT_SIZE, "main",
                    context.pipelineCacheHandle());
            if (pipeline == null) {
                return Result.failure("Compute pipeline creation failed", deviceName);
            }
            resources.add(pipeline);

            CommandPool commands = CommandPool.create(device);
            if (commands == null) {
                return Result.failure("Command pool creation failed", deviceName);
            }
            resources.add(commands);

            long bytes = (long) ELEMENT_COUNT * Float.BYTES;

            GpuBuffer bufferA = storage(device, allocator, bytes, resources);
            GpuBuffer bufferB = storage(device, allocator, bytes, resources);
            GpuBuffer bufferC = storage(device, allocator, bytes, resources);
            GpuBuffer stagingA = staging(device, allocator, bytes,
                    VK10.VK_BUFFER_USAGE_TRANSFER_SRC_BIT, DeviceMemory.Use.HOST_UPLOAD,
                    resources);
            GpuBuffer stagingB = staging(device, allocator, bytes,
                    VK10.VK_BUFFER_USAGE_TRANSFER_SRC_BIT, DeviceMemory.Use.HOST_UPLOAD,
                    resources);
            GpuBuffer stagingC = staging(device, allocator, bytes,
                    VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT, DeviceMemory.Use.HOST_READBACK,
                    resources);

            if (bufferA == null || bufferB == null || bufferC == null
                    || stagingA == null || stagingB == null || stagingC == null) {
                return Result.failure("Buffer allocation failed; "
                        + allocator.allocatedBytes() + " bytes were in use", deviceName);
            }

            float[] inputA = new float[ELEMENT_COUNT];
            float[] inputB = new float[ELEMENT_COUNT];
            fillInputs(inputA, inputB);

            String failure = upload(stagingA, inputA);
            if (failure == null) {
                failure = upload(stagingB, inputB);
            }
            if (failure != null) {
                return Result.failure(failure, deviceName);
            }

            long descriptorSet = pipeline.acquireDescriptorSet(
                    List.of(bufferA, bufferB, bufferC));
            if (descriptorSet == VK10.VK_NULL_HANDLE) {
                return Result.failure("No descriptor set was available", deviceName);
            }

            ByteBuffer pushConstants = MemoryUtil.memAlloc(PUSH_CONSTANT_SIZE)
                    .order(ByteOrder.nativeOrder());
            pushConstants.putInt(0, ELEMENT_COUNT);
            pushConstants.putFloat(4, SCALE);

            try {
                int groups = (ELEMENT_COUNT + WORKGROUP_SIZE - 1) / WORKGROUP_SIZE;
                failure = commands.submit(commandBuffer -> {
                    copy(commandBuffer, stagingA, bufferA, bytes);
                    copy(commandBuffer, stagingB, bufferB, bytes);

                    // Transfers must complete before the shader reads them.
                    barrier(commandBuffer,
                            VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                            VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                            VK10.VK_ACCESS_TRANSFER_WRITE_BIT,
                            VK10.VK_ACCESS_SHADER_READ_BIT);

                    pipeline.dispatch(commandBuffer, descriptorSet, pushConstants, groups);

                    // And the shader must finish before the result is copied back.
                    barrier(commandBuffer,
                            VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                            VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                            VK10.VK_ACCESS_SHADER_WRITE_BIT,
                            VK10.VK_ACCESS_TRANSFER_READ_BIT);

                    copy(commandBuffer, bufferC, stagingC, bytes);
                });
            } finally {
                MemoryUtil.memFree(pushConstants);
            }

            if (failure != null) {
                return Result.failure("Dispatch failed: " + failure, deviceName);
            }

            float[] output = new float[ELEMENT_COUNT];
            failure = download(stagingC, output);
            if (failure != null) {
                return Result.failure(failure, deviceName);
            }

            return verify(inputA, inputB, output, deviceName, compiled.cached(),
                    System.nanoTime() - started, allocator, resources);

        } catch (Throwable t) {
            LOGGER.error("Compute self-test threw", t);
            return Result.failure("Self-test threw: " + t, deviceName);
        } finally {
            closeAll(resources);
        }
    }

    // ---- setup helpers ----

    private static GpuBuffer storage(LogicalDevice device, DeviceMemory allocator,
                                     long bytes, List<AutoCloseable> resources) {
        GpuBuffer buffer = GpuBuffer.create(device, allocator, bytes,
                VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT
                        | VK10.VK_BUFFER_USAGE_TRANSFER_SRC_BIT
                        | VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT,
                DeviceMemory.Use.DEVICE_LOCAL);
        if (buffer != null) {
            resources.add(buffer);
        }
        return buffer;
    }

    private static GpuBuffer staging(LogicalDevice device, DeviceMemory allocator, long bytes,
                                     int usage, DeviceMemory.Use use,
                                     List<AutoCloseable> resources) {
        GpuBuffer buffer = GpuBuffer.create(device, allocator, bytes, usage, use);
        if (buffer != null) {
            resources.add(buffer);
        }
        return buffer;
    }

    /**
     * Fill the inputs with values that are awkward on purpose.
     *
     * <p>Round numbers would pass even if the shader dropped the fractional
     * part of every value, so the inputs are chosen to have bits well down the
     * mantissa and to vary from element to element.
     */
    private static void fillInputs(float[] a, float[] b) {
        for (int i = 0; i < a.length; i++) {
            a[i] = (i % 1000) * 0.001f + 1.0f;
            b[i] = (i % 977) * 0.002f - 0.5f;
        }
    }

    private static String upload(GpuBuffer buffer, float[] values) {
        ByteBuffer data = MemoryUtil.memAlloc(values.length * Float.BYTES)
                .order(ByteOrder.nativeOrder());
        try {
            data.asFloatBuffer().put(values);
            return buffer.write(data);
        } finally {
            MemoryUtil.memFree(data);
        }
    }

    private static String download(GpuBuffer buffer, float[] values) {
        ByteBuffer data = MemoryUtil.memAlloc(values.length * Float.BYTES)
                .order(ByteOrder.nativeOrder());
        try {
            String failure = buffer.read(data);
            if (failure != null) {
                return failure;
            }
            data.rewind();
            data.asFloatBuffer().get(values);
            return null;
        } finally {
            MemoryUtil.memFree(data);
        }
    }

    private static void copy(org.lwjgl.vulkan.VkCommandBuffer commandBuffer,
                             GpuBuffer source, GpuBuffer destination, long bytes) {
        try (org.lwjgl.system.MemoryStack stack = org.lwjgl.system.MemoryStack.stackPush()) {
            VkBufferCopy.Buffer region = VkBufferCopy.calloc(1, stack);
            region.get(0).srcOffset(0).dstOffset(0).size(bytes);
            VK10.vkCmdCopyBuffer(commandBuffer, source.handle(), destination.handle(), region);
        }
    }

    private static void barrier(org.lwjgl.vulkan.VkCommandBuffer commandBuffer,
                                int sourceStage, int destinationStage,
                                int sourceAccess, int destinationAccess) {
        try (org.lwjgl.system.MemoryStack stack = org.lwjgl.system.MemoryStack.stackPush()) {
            VkMemoryBarrier.Buffer memoryBarrier = VkMemoryBarrier.calloc(1, stack);
            memoryBarrier.get(0)
                    .sType(VK10.VK_STRUCTURE_TYPE_MEMORY_BARRIER)
                    .srcAccessMask(sourceAccess)
                    .dstAccessMask(destinationAccess);

            VK10.vkCmdPipelineBarrier(commandBuffer, sourceStage, destinationStage, 0,
                    memoryBarrier, null, null);
        }
    }

    // ---- verification ----

    private static Result verify(float[] a, float[] b, float[] actual, String deviceName,
                                 boolean shaderCached, long elapsedNanos,
                                 DeviceMemory allocator, List<AutoCloseable> resources) {
        double worstRelative = 0;
        int mismatches = 0;
        int firstMismatch = -1;

        for (int i = 0; i < actual.length; i++) {
            double expected = (double) a[i] * SCALE + b[i];
            double difference = Math.abs(expected - actual[i]);
            double relative = difference / Math.max(1e-12, Math.abs(expected));

            if (relative > worstRelative) {
                worstRelative = relative;
            }
            if (relative > TOLERANCE) {
                mismatches++;
                if (firstMismatch < 0) {
                    firstMismatch = i;
                }
            }
        }

        long durationMs = elapsedNanos / 1_000_000;

        // Close resources before reading the leak count, so what remains is a
        // genuine leak rather than something still in use.
        closeAll(resources);
        resources.clear();
        int leaked = allocator.liveAllocations();

        if (mismatches > 0) {
            int i = firstMismatch;
            double expected = (double) a[i] * SCALE + b[i];
            return new Result(false,
                    mismatches + " of " + actual.length + " elements exceeded a relative error of "
                            + TOLERANCE + ". First at index " + i + ": expected " + expected
                            + ", got " + actual[i] + ".",
                    deviceName, actual.length, worstRelative, mismatches, durationMs,
                    shaderCached, leaked);
        }

        return new Result(true,
                actual.length + " elements matched the CPU reference; worst relative error "
                        + String.format("%.3e", worstRelative) + ".",
                deviceName, actual.length, worstRelative, 0, durationMs, shaderCached, leaked);
    }

    // ---- plumbing ----

    private static String readShader() {
        try (InputStream stream = ComputeSelfTest.class.getResourceAsStream(SHADER_PATH)) {
            if (stream == null) {
                return null;
            }
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            LOGGER.error("Could not read {}", SHADER_PATH, e);
            return null;
        }
    }

    /** Close in reverse order of creation, so dependents go before what they use. */
    private static void closeAll(List<AutoCloseable> resources) {
        for (int i = resources.size() - 1; i >= 0; i--) {
            try {
                resources.get(i).close();
            } catch (Exception e) {
                LOGGER.warn("Failed to close {}: {}",
                        resources.get(i).getClass().getSimpleName(), e.toString());
            }
        }
    }
}
