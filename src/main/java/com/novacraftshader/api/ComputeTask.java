package com.novacraftshader.api;

import com.novacraftshader.core.CommandPool;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Compute work that has been handed to the GPU.
 *
 * <p>Returned by {@link ComputeSession#dispatchAsync}. The GPU is already
 * working; this is how the caller finds out when it stops.
 *
 * <p>Why this exists: a mod doing per-frame compute cannot block the render
 * thread waiting for it. Submitting and checking back next frame is the whole
 * reason to use the GPU for the work in the first place.
 *
 * <pre>
 * ComputeTask task = session.dispatchAsync(program, buffers, params, groups);
 * // ... get on with the frame ...
 * if (task.isComplete()) {
 *     output.read(results);
 *     task.close();
 * }
 * </pre>
 *
 * <p>Close it when done, or the command buffer and fence behind it stay
 * allocated. Closing the session releases anything still outstanding.
 *
 * <p>Results are not readable until the task completes. Reading a buffer
 * written by unfinished work returns whatever happened to be there.
 */
public final class ComputeTask implements AutoCloseable {

    private final ComputeSession session;
    private final CommandPool.Submission submission;
    private final String description;
    private final long timeoutNanos;

    /**
     * The program and buffers this dispatch is using.
     *
     * <p>Held so they cannot be released while the GPU is still reading them.
     * The descriptor set points at these buffers until the work completes.
     */
    private final ComputeProgram program;
    private final List<ComputeBuffer> bound;
    private final long descriptorSet;

    private CompletableFuture<Void> future;
    private boolean closed;

    ComputeTask(ComputeSession session, CommandPool.Submission submission,
                String description, long timeoutNanos,
                ComputeProgram program, List<ComputeBuffer> bound, long descriptorSet) {
        this.session = session;
        this.submission = submission;
        this.description = description;
        this.timeoutNanos = timeoutNanos;
        this.program = program;
        this.bound = List.copyOf(bound);
        this.descriptorSet = descriptorSet;
    }

    /** What this task is running. Appears in error messages. */
    public String description() {
        return description;
    }

    /** Whether the GPU has finished. Does not block. */
    public boolean isComplete() {
        return closed || submission.isComplete();
    }

    /**
     * Wait for the work to finish.
     *
     * @throws ComputeException if the device does not finish in time
     */
    public void await() {
        if (closed) {
            return;
        }
        String failure = submission.await(timeoutNanos);
        if (failure != null) {
            throw new ComputeException("Waiting for " + description + " failed: " + failure);
        }
    }

    /**
     * Wait for the work to finish, up to a limit.
     *
     * @param timeout how long to wait
     * @param unit    the unit of that
     * @return true if it finished
     */
    public boolean await(long timeout, TimeUnit unit) {
        if (closed) {
            return true;
        }
        return submission.await(unit.toNanos(timeout)) == null;
    }

    /**
     * A future that completes when the GPU does.
     *
     * <p>Backed by the session's waiter thread, which blocks on the fence
     * rather than polling. Repeated calls return the same future.
     */
    public CompletableFuture<Void> asFuture() {
        synchronized (this) {
            if (future == null) {
                future = CompletableFuture.runAsync(this::await, session.waiter());
            }
            return future;
        }
    }

    /**
     * Release the command buffer and fence.
     *
     * <p>Waits for the work first: handing back objects the device is still
     * reading is undefined behaviour, not an error it will report.
     */
    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        session.forget(this);

        // Waits for the GPU before anything is handed back.
        submission.close();

        program.pipeline().releaseDescriptorSet(descriptorSet);
        bound.forEach(ComputeBuffer::release);
    }
}
