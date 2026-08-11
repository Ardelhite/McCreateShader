package com.novacraftshader.api;

import com.novacraftshader.core.CommandPool;
import com.novacraftshader.core.ComputePipeline;
import com.novacraftshader.core.DeviceMemory;
import com.novacraftshader.core.LogicalDevice;
import com.novacraftshader.core.ShaderCompiler;
import com.novacraftshader.core.SpirvReflection;
import com.novacraftshader.core.VulkanContext;
import org.lwjgl.util.shaderc.Shaderc;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkMemoryBarrier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * A mod's handle on the GPU for compute work.
 *
 * <p>Each session owns its own memory allocator and command pool over the
 * shared device. That is deliberate: resources are attributable to whoever
 * created them, one mod closing its session cannot take another's buffers with
 * it, and a leak is reported against the session that caused it rather than as
 * an anonymous total.
 *
 * <p>Close it when done, ideally with try-with-resources. Closing releases
 * every buffer and program made from it, so forgetting to close one of those is
 * untidy rather than fatal -- but it is reported.
 *
 * <pre>
 * ComputeSupport support = NovaCraftShaderCompute.support();
 * if (!support.isUsable()) {
 *     LOGGER.info("No compute here: {}", support.detail());
 *     return;
 * }
 * try (ComputeSession session = NovaCraftShaderCompute.open("mymod")) {
 *     ComputeProgram program = session.compile(source, "blur", 2, 0);
 *     ComputeBuffer input = session.createFloatBuffer(count);
 *     ComputeBuffer output = session.createFloatBuffer(count);
 *     input.write(values);
 *     session.dispatch(program, List.of(input, output), null,
 *                      program.workgroupsFor(count));
 *     output.read(results);
 * }
 * </pre>
 *
 * <p>Not thread-safe. Use one session per thread, or synchronize externally.
 */
public final class ComputeSession implements AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(ComputeSession.class);

    private final String owner;
    private final VulkanContext context;
    private final LogicalDevice device;
    private final DeviceMemory allocator;
    private final CommandPool commands;

    private final Set<ComputeBuffer> buffers =
            Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    private final Set<ComputeProgram> programs =
            Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    private final Set<ComputeTask> tasks =
            Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());

    private ExecutorService waiter;
    private boolean closed;

    ComputeSession(String owner, VulkanContext context, LogicalDevice device) {
        this.owner = owner;
        this.context = context;
        this.device = device;
        this.allocator = new DeviceMemory(device);
        this.commands = CommandPool.create(device);

        if (commands == null) {
            allocator.close();
            throw new ComputeException("Could not create a command pool on "
                    + device.info().name() + ".");
        }
        LOGGER.debug("Compute session opened for '{}'", owner);
    }

    /** Who opened this session. Appears in leak reports. */
    public String owner() {
        return owner;
    }

    /** What this session is running on. */
    public ComputeSupport support() {
        return NovaCraftShaderCompute.support();
    }

    // ---- resources ----

    /**
     * Allocate a buffer.
     *
     * @param bytes size in bytes
     */
    public ComputeBuffer createBuffer(long bytes) {
        requireOpen();
        if (bytes <= 0) {
            throw new ComputeException("Buffer size must be positive, got " + bytes + ".");
        }

        long limit = device.info().limits().getOrDefault("maxStorageBufferRange", Long.MAX_VALUE);
        if (bytes > limit) {
            throw new ComputeException("Requested " + bytes + " bytes but this device caps a "
                    + "storage buffer at " + limit + " (maxStorageBufferRange). Split the work.");
        }

        ComputeBuffer buffer = new ComputeBuffer(this, device, allocator, commands, bytes);
        buffers.add(buffer);
        return buffer;
    }

    /** Allocate a buffer sized for a number of 32-bit floats. */
    public ComputeBuffer createFloatBuffer(int floats) {
        return createBuffer((long) floats * Float.BYTES);
    }

    /**
     * Compile a GLSL compute shader and build a pipeline for it.
     *
     * <p>The declared layout is checked against the compiled binary. A
     * disagreement is refused here rather than producing wrong results later.
     *
     * @param source           GLSL source
     * @param name             a name for diagnostics
     * @param storageBuffers   how many storage buffers the shader binds
     * @param pushConstantSize push constant bytes, or 0 for none
     */
    public ComputeProgram compile(String source, String name,
                                  int storageBuffers, int pushConstantSize) {
        requireOpen();

        ShaderCompiler compiler = context.shaderCompiler();
        if (compiler == null) {
            throw new ComputeException("The shader compiler is unavailable.");
        }

        ShaderCompiler.Result compiled = compiler.compile(
                source, Shaderc.shaderc_compute_shader, name, "main");
        if (!compiled.isSuccess()) {
            throw new ComputeException(compiled.error());
        }

        String mismatch = ComputePipeline.checkContract(
                compiled.spirv(), storageBuffers, pushConstantSize, "main");
        if (mismatch != null) {
            throw new ComputeException("Shader '" + name + "' does not match its declared "
                    + "layout. " + mismatch);
        }

        long module = compiler.createModule(device, compiled.spirv());
        if (module == VK10.VK_NULL_HANDLE) {
            throw new ComputeException("Could not create a shader module for '" + name + "'.");
        }

        ComputePipeline pipeline = ComputePipeline.create(
                device, module, compiled.spirv(), storageBuffers, pushConstantSize, "main",
                context.pipelineCacheHandle());
        if (pipeline == null) {
            throw new ComputeException("Could not create a pipeline for '" + name + "'.");
        }

        SpirvReflection.Contract contract =
                SpirvReflection.reflect(compiled.spirv()).orElse(null);
        ComputeProgram program = new ComputeProgram(
                this, pipeline, name, storageBuffers, pushConstantSize, contract);
        programs.add(program);

        LOGGER.debug("Compiled '{}' for '{}' ({} buffers, {} push constant bytes, local size {})",
                name, owner, storageBuffers, pushConstantSize, program.workgroupSize());
        return program;
    }

    // ---- execution ----

    /**
     * Run a program and wait for it to finish.
     *
     * <p>The straightforward choice when the result is needed immediately. Use
     * {@link #dispatchAsync} instead from a thread that must not block, such as
     * the render thread.
     *
     * @param program     the program to run
     * @param bound       buffers in binding order; must match what the program declares
     * @param pushConstants push constant data, or null when the program has none
     * @param workgroups  how many workgroups to dispatch
     */
    public void dispatch(ComputeProgram program, List<ComputeBuffer> bound,
                         ByteBuffer pushConstants, int workgroups) {
        try (ComputeTask task = dispatchAsync(program, bound, pushConstants, workgroups)) {
            task.await();
        }
    }

    /**
     * Run a program without waiting for it.
     *
     * <p>The returned task is how the caller learns the work has finished, and
     * closing it is what releases the command buffer behind it. Buffers written
     * by the program must not be read until the task completes.
     *
     * @param program     the program to run
     * @param bound       buffers in binding order; must match what the program declares
     * @param pushConstants push constant data, or null when the program has none
     * @param workgroups  how many workgroups to dispatch
     */
    public ComputeTask dispatchAsync(ComputeProgram program, List<ComputeBuffer> bound,
                                     ByteBuffer pushConstants, int workgroups) {
        requireOpen();
        program.requireOpen();

        if (bound.size() != program.storageBuffers()) {
            throw new ComputeException("Program '" + program.name() + "' binds "
                    + program.storageBuffers() + " storage buffer(s) but " + bound.size()
                    + " were supplied.");
        }
        if (workgroups <= 0) {
            throw new ComputeException("Workgroup count must be positive, got "
                    + workgroups + ".");
        }
        checkWorkgroupLimit(workgroups);

        if (program.pushConstantSize() > 0) {
            if (pushConstants == null) {
                throw new ComputeException("Program '" + program.name() + "' expects "
                        + program.pushConstantSize() + " push constant byte(s) but none "
                        + "were supplied.");
            }
            if (pushConstants.remaining() != program.pushConstantSize()) {
                throw new ComputeException("Program '" + program.name() + "' expects "
                        + program.pushConstantSize() + " push constant byte(s) but "
                        + pushConstants.remaining() + " were supplied.");
            }
        }

        // A set per dispatch. Sharing one across overlapping dispatches means
        // the second rewrites bindings the first is still reading.
        long descriptorSet = program.pipeline().acquireDescriptorSet(
                bound.stream().map(ComputeBuffer::storage).toList());
        if (descriptorSet == VK10.VK_NULL_HANDLE) {
            throw new ComputeException("No descriptor set was available for '"
                    + program.name() + "'. Close finished ComputeTasks before "
                    + "dispatching more work.");
        }

        // Hold the buffers for the duration. Closing one while its descriptor
        // set still points at it corrupts memory rather than failing cleanly.
        bound.forEach(ComputeBuffer::retain);

        CommandPool.Submission submission = commands.submitAsync(commandBuffer -> {
            // Anything transferred into these buffers happened in an earlier
            // submission that was waited on, so ordering across submissions is
            // settled. This barrier covers the shader's own writes, which the
            // readback that follows has to see.
            program.pipeline().dispatch(commandBuffer, descriptorSet,
                    pushConstants, workgroups);
            barrier(commandBuffer);
        });

        if (submission == null) {
            bound.forEach(ComputeBuffer::release);
            program.pipeline().releaseDescriptorSet(descriptorSet);
            throw new ComputeException("Dispatch of '" + program.name()
                    + "' could not be submitted; see the log for the Vulkan error.");
        }

        ComputeTask task = new ComputeTask(this, submission,
                "dispatch of '" + program.name() + "'", CommandPool.DEFAULT_TIMEOUT_NANOS,
                program, bound, descriptorSet);
        tasks.add(task);
        return task;
    }

    // ---- diagnostics ----

    /**
     * What this session is holding.
     *
     * @param owner            who opened it
     * @param buffers          open buffers
     * @param programs         open programs
     * @param tasks            dispatches not yet closed
     * @param allocatedBytes   device memory currently held
     * @param peakBytes        the most held at once
     * @param liveAllocations  allocations not yet freed
     */
    public record Usage(String owner, int buffers, int programs, int tasks,
                        long allocatedBytes, long peakBytes, int liveAllocations) {
    }

    /** A snapshot of what this session holds, for leak hunting. */
    public Usage usage() {
        return new Usage(owner, buffers.size(), programs.size(), tasks.size(),
                allocator.allocatedBytes(), allocator.peakBytes(),
                allocator.liveAllocations());
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;

        // Work still on the GPU has to finish before anything it touches is
        // released. Closing a task waits for its fence, so this both drains the
        // queue and frees the command buffers.
        int leakedTasks = tasks.size();
        for (ComputeTask task : new ArrayList<>(tasks)) {
            task.close();
        }

        // Copy first: closing removes entries from these sets.
        int leakedBuffers = buffers.size();
        int leakedPrograms = programs.size();
        for (ComputeBuffer buffer : new ArrayList<>(buffers)) {
            buffer.close();
        }
        for (ComputeProgram program : new ArrayList<>(programs)) {
            program.close();
        }

        if (leakedBuffers > 0 || leakedPrograms > 0 || leakedTasks > 0) {
            LOGGER.warn("Session '{}' closed with {} buffer(s), {} program(s) and {} task(s) "
                            + "still open. They have been released, but the owner should "
                            + "close them.",
                    owner, leakedBuffers, leakedPrograms, leakedTasks);
        }

        if (waiter != null) {
            waiter.shutdown();
            try {
                if (!waiter.awaitTermination(5, TimeUnit.SECONDS)) {
                    LOGGER.warn("Session '{}' waiter thread did not stop; forcing it.", owner);
                    waiter.shutdownNow();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                waiter.shutdownNow();
            }
            waiter = null;
        }

        commands.close();
        allocator.close();
        LOGGER.debug("Compute session closed for '{}'", owner);
    }

    // ---- internals ----

    DeviceMemory allocator() {
        return allocator;
    }

    /**
     * The thread that blocks on fences for {@link ComputeTask#asFuture()}.
     *
     * <p>One per session, created on first use. A thread that waits on a fence
     * costs nothing while idle, and the queue completes work in submission
     * order anyway, so a single waiter loses no parallelism.
     */
    synchronized ExecutorService waiter() {
        if (waiter == null) {
            waiter = Executors.newSingleThreadExecutor(runnable -> {
                Thread thread = new Thread(runnable, "novacraftshader-compute-" + owner);
                thread.setDaemon(true);
                return thread;
            });
        }
        return waiter;
    }

    void forget(ComputeTask task) {
        tasks.remove(task);
    }

    void forget(ComputeBuffer buffer) {
        buffers.remove(buffer);
    }

    void forget(ComputeProgram program) {
        programs.remove(program);
    }

    private void checkWorkgroupLimit(int workgroups) {
        long limit = device.info().limits()
                .getOrDefault("maxComputeWorkGroupCountX", Long.MAX_VALUE);
        if (workgroups > limit) {
            throw new ComputeException("Asked for " + workgroups + " workgroups but this "
                    + "device allows " + limit + " in x (maxComputeWorkGroupCountX).");
        }
    }

    private static void barrier(org.lwjgl.vulkan.VkCommandBuffer commandBuffer) {
        try (org.lwjgl.system.MemoryStack stack = org.lwjgl.system.MemoryStack.stackPush()) {
            VkMemoryBarrier.Buffer memoryBarrier = VkMemoryBarrier.calloc(1, stack);
            memoryBarrier.get(0)
                    .sType(VK10.VK_STRUCTURE_TYPE_MEMORY_BARRIER)
                    .srcAccessMask(VK10.VK_ACCESS_SHADER_WRITE_BIT)
                    .dstAccessMask(VK10.VK_ACCESS_TRANSFER_READ_BIT
                            | VK10.VK_ACCESS_SHADER_READ_BIT);

            VK10.vkCmdPipelineBarrier(commandBuffer,
                    VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                    VK10.VK_PIPELINE_STAGE_TRANSFER_BIT
                            | VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                    0, memoryBarrier, null, null);
        }
    }

    private void requireOpen() {
        if (closed) {
            throw new ComputeException("This session has been closed.");
        }
        if (device.isLost()) {
            // Predictable and immediate, rather than every call discovering it
            // separately and timing out on its own schedule.
            throw new ComputeException("The GPU was lost: " + device.lostReason()
                    + ". Compute is unavailable for the rest of this session. Close this "
                    + "session and check NovaCraftShaderCompute.support() before opening "
                    + "another.");
        }
    }
}
