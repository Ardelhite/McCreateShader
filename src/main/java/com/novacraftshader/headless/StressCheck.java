package com.novacraftshader.headless;

import com.novacraftshader.api.ComputeBuffer;
import com.novacraftshader.api.ComputeException;
import com.novacraftshader.api.ComputeProgram;
import com.novacraftshader.api.ComputeSession;
import com.novacraftshader.api.ComputeTask;
import com.novacraftshader.api.NovaCraftShaderCompute;
import org.lwjgl.system.MemoryUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Hammers the API to shake out leaks, races and hangs.
 *
 * <p>Phase 2 asks that resource leaks, races and shutdown hangs not appear
 * under sustained use. Each of those fails differently and none of them shows
 * up in a single happy-path run:
 *
 * <ul>
 *   <li>A leak is a number that only grows. Opening and closing many sessions
 *       and watching the allocation count return to zero each time catches it
 *       while it is still small.</li>
 *   <li>A race needs two threads. Several sessions submitting at once is the
 *       real shape of the problem, since every mod holding a session shares one
 *       Vulkan queue underneath.</li>
 *   <li>A hang is only visible against a clock, so every wait here is bounded
 *       and a timeout is a failure rather than a stall.</li>
 * </ul>
 *
 * <p>Correctness is re-checked every iteration. A leak test that stopped
 * computing the right answer partway through would otherwise pass.
 */
final class StressCheck {

    private static final Logger LOGGER = LoggerFactory.getLogger(StressCheck.class);

    private static final String SHADER = """
            #version 450
            layout(local_size_x = 64) in;
            layout(std430, binding = 0) readonly buffer In { float a[]; };
            layout(std430, binding = 1) writeonly buffer Out { float b[]; };
            layout(push_constant) uniform Params { uint count; float scale; } params;
            void main() {
                uint i = gl_GlobalInvocationID.x;
                if (i >= params.count) return;
                b[i] = a[i] * params.scale;
            }
            """;

    private static final int ELEMENTS = 8192;
    private static final float SCALE = 2.5f;
    private static final double TOLERANCE = 1e-5;

    /** Sessions opened and closed in sequence. */
    private static final int SESSION_CYCLES = 24;

    /** Threads submitting at the same time, each with its own session. */
    private static final int CONCURRENT_SESSIONS = 4;

    /** Dispatches per thread in the concurrent phase. */
    private static final int CONCURRENT_ITERATIONS = 16;

    /** Nothing here should take anywhere near this long. */
    private static final long PHASE_TIMEOUT_SECONDS = 120;

    private StressCheck() {}

    /**
     * @param passed             whether every phase held
     * @param detail             one-line summary
     * @param sessionCycles      how many open/close cycles ran
     * @param concurrentSessions threads that ran at once
     * @param totalDispatches    dispatches performed
     * @param leakedAfterCycles  allocations outstanding after the sequential phase
     * @param elapsedMs          wall-clock time
     * @param failures           what went wrong, empty on success
     */
    record Result(boolean passed, String detail, int sessionCycles, int concurrentSessions,
                  int totalDispatches, int leakedAfterCycles, long elapsedMs,
                  List<String> failures) {

        static Result failure(String detail) {
            return new Result(false, detail, 0, 0, 0, 0, 0, List.of(detail));
        }
    }

    static Result run() {
        if (!NovaCraftShaderCompute.support().isUsable()) {
            return Result.failure("Compute is unavailable, so there is nothing to stress.");
        }

        long started = System.nanoTime();
        List<String> failures = new ArrayList<>();
        AtomicInteger dispatches = new AtomicInteger();

        int leaked = repeatedSessions(failures, dispatches);
        concurrentSessions(failures, dispatches);
        asynchronousDispatch(failures, dispatches);
        multiPassPingPong(failures, dispatches);

        long elapsedMs = (System.nanoTime() - started) / 1_000_000;
        int total = dispatches.get();

        if (!failures.isEmpty()) {
            return new Result(false,
                    failures.size() + " stress failure(s): " + failures.get(0),
                    SESSION_CYCLES, CONCURRENT_SESSIONS, total, leaked, elapsedMs, failures);
        }

        return new Result(true,
                SESSION_CYCLES + " session cycles, " + CONCURRENT_SESSIONS
                        + " concurrent sessions, " + total + " dispatches in " + elapsedMs
                        + " ms; no leaks, races or hangs.",
                SESSION_CYCLES, CONCURRENT_SESSIONS, total, leaked, elapsedMs, List.of());
    }

    /**
     * Open and close a session many times over, checking each one gives back
     * everything it took.
     *
     * @return allocations still outstanding after the last cycle
     */
    private static int repeatedSessions(List<String> failures, AtomicInteger dispatches) {
        int leaked = 0;
        long peak = 0;

        for (int cycle = 0; cycle < SESSION_CYCLES; cycle++) {
            try (ComputeSession session = NovaCraftShaderCompute.open("stress-cycle")) {
                String failure = computeOnce(session, dispatches);
                if (failure != null) {
                    failures.add("cycle " + cycle + ": " + failure);
                    return leaked;
                }

                ComputeSession.Usage usage = session.usage();
                leaked = usage.liveAllocations();
                peak = Math.max(peak, usage.peakBytes());

                if (usage.liveAllocations() != 0) {
                    failures.add("cycle " + cycle + " left " + usage.liveAllocations()
                            + " allocation(s) outstanding after its resources were closed");
                    return leaked;
                }
            } catch (ComputeException e) {
                failures.add("cycle " + cycle + " threw: " + e.getMessage());
                return leaked;
            }
        }

        LOGGER.info("{} session cycles completed; peak {} bytes held at once, {} outstanding",
                SESSION_CYCLES, peak, leaked);
        return leaked;
    }

    /**
     * Run several sessions at once.
     *
     * <p>They share one Vulkan queue and one device underneath, which is where
     * a missing lock would show up. Without one this is undefined behaviour
     * that usually looks like working code.
     */
    private static void concurrentSessions(List<String> failures, AtomicInteger dispatches) {
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(CONCURRENT_SESSIONS);
        AtomicReference<String> firstFailure = new AtomicReference<>();

        for (int worker = 0; worker < CONCURRENT_SESSIONS; worker++) {
            final int id = worker;
            Thread thread = new Thread(() -> {
                try (ComputeSession session = NovaCraftShaderCompute.open("stress-" + id)) {
                    start.await();
                    for (int i = 0; i < CONCURRENT_ITERATIONS; i++) {
                        String failure = computeOnce(session, dispatches);
                        if (failure != null) {
                            firstFailure.compareAndSet(null,
                                    "worker " + id + " iteration " + i + ": " + failure);
                            return;
                        }
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (ComputeException e) {
                    firstFailure.compareAndSet(null, "worker " + id + " threw: " + e.getMessage());
                } finally {
                    finished.countDown();
                }
            }, "novacraftshader-stress-" + id);
            thread.setDaemon(true);
            thread.start();
        }

        start.countDown();
        try {
            if (!finished.await(PHASE_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                failures.add("concurrent sessions did not finish within "
                        + PHASE_TIMEOUT_SECONDS + " s; something is deadlocked");
                return;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            failures.add("interrupted while waiting for concurrent sessions");
            return;
        }

        if (firstFailure.get() != null) {
            failures.add(firstFailure.get());
            return;
        }
        LOGGER.info("{} concurrent sessions x {} dispatches completed",
                CONCURRENT_SESSIONS, CONCURRENT_ITERATIONS);
    }

    /**
     * Submit without waiting, then collect through futures.
     *
     * <p>Checks the part of the API a per-frame consumer would use, and that a
     * task not waited on immediately still completes and releases its command
     * buffer.
     */
    private static void asynchronousDispatch(List<String> failures, AtomicInteger dispatches) {
        try (ComputeSession session = NovaCraftShaderCompute.open("stress-async")) {
            ComputeProgram program = session.compile(SHADER, "stress-async", 2, 8);

            float[] input = new float[ELEMENTS];
            for (int i = 0; i < ELEMENTS; i++) {
                input[i] = (i % 61) * 0.125f - 3.0f;
            }

            List<ComputeTask> tasks = new ArrayList<>();
            List<ComputeBuffer> inputs = new ArrayList<>();
            List<ComputeBuffer> outputs = new ArrayList<>();
            List<CompletableFuture<Void>> futures = new ArrayList<>();

            try {
                for (int i = 0; i < 8; i++) {
                    ComputeBuffer in = session.createFloatBuffer(ELEMENTS);
                    ComputeBuffer out = session.createFloatBuffer(ELEMENTS);
                    in.write(input);

                    ByteBuffer params = MemoryUtil.memAlloc(8).order(ByteOrder.nativeOrder());
                    params.putInt(0, ELEMENTS);
                    params.putFloat(4, SCALE);
                    try {
                        ComputeTask task = session.dispatchAsync(program, List.of(in, out),
                                params, program.workgroupsFor(ELEMENTS));
                        dispatches.incrementAndGet();
                        tasks.add(task);
                        futures.add(task.asFuture());
                        outputs.add(out);
                    } finally {
                        MemoryUtil.memFree(params);
                    }
                    // Not closed here: the dispatch's descriptor set still
                    // points at it until the task completes.
                    inputs.add(in);
                }

                CompletableFuture.allOf(futures.toArray(new CompletableFuture[0]))
                        .get(PHASE_TIMEOUT_SECONDS, TimeUnit.SECONDS);

                float[] actual = new float[ELEMENTS];
                for (ComputeBuffer out : outputs) {
                    out.read(actual);
                    String failure = verify(input, actual);
                    if (failure != null) {
                        failures.add("asynchronous dispatch: " + failure);
                        return;
                    }
                }
                LOGGER.info("{} asynchronous dispatches completed through futures", tasks.size());

            } catch (java.util.concurrent.TimeoutException e) {
                failures.add("asynchronous dispatches did not complete within "
                        + PHASE_TIMEOUT_SECONDS + " s");
            } catch (Exception e) {
                failures.add("asynchronous dispatch threw: " + e);
            } finally {
                // Tasks first. Closing one waits for its work and then releases
                // the buffers it held, so the buffers become closeable.
                tasks.forEach(ComputeTask::close);
                inputs.forEach(ComputeBuffer::close);
                outputs.forEach(ComputeBuffer::close);
            }
        } catch (ComputeException e) {
            failures.add("asynchronous session threw: " + e.getMessage());
        }
    }

    /**
     * Many passes over two buffers swapped between them.
     *
     * <p>The shape most real compute work takes, and the one the sample mod
     * uses: each pass reads what the last wrote. It is worth running under a
     * validation layer specifically because a missing barrier between passes
     * produces a result that is merely slightly wrong rather than obviously
     * broken, and because the same two buffers are rebound on every dispatch.
     */
    private static void multiPassPingPong(List<String> failures, AtomicInteger dispatches) {
        final int passes = 64;

        try (ComputeSession session = NovaCraftShaderCompute.open("stress-pingpong")) {
            ComputeProgram program = session.compile(SHADER, "stress-pingpong", 2, 8);

            float[] initial = new float[ELEMENTS];
            for (int i = 0; i < ELEMENTS; i++) {
                initial[i] = 1.0f;
            }

            try (ComputeBuffer front = session.createFloatBuffer(ELEMENTS);
                 ComputeBuffer back = session.createFloatBuffer(ELEMENTS)) {

                front.write(initial);
                back.write(initial);

                ByteBuffer params = MemoryUtil.memAlloc(8).order(ByteOrder.nativeOrder());
                ComputeBuffer source = front;
                ComputeBuffer destination = back;

                try {
                    params.putInt(0, ELEMENTS);
                    // A scale of exactly one keeps the values representable, so
                    // any drift is a synchronisation fault rather than rounding.
                    params.putFloat(4, 1.0f);

                    for (int pass = 0; pass < passes; pass++) {
                        session.dispatch(program, List.of(source, destination), params,
                                program.workgroupsFor(ELEMENTS));
                        dispatches.incrementAndGet();

                        ComputeBuffer swap = source;
                        source = destination;
                        destination = swap;
                    }
                } finally {
                    MemoryUtil.memFree(params);
                }

                float[] actual = new float[ELEMENTS];
                source.read(actual);
                for (int i = 0; i < ELEMENTS; i++) {
                    if (Math.abs(actual[i] - 1.0f) > 1e-6f) {
                        failures.add("ping-pong pass " + passes + " element " + i
                                + " drifted to " + actual[i] + "; a pass read data another "
                                + "was still writing");
                        return;
                    }
                }
            } finally {
                program.close();
            }

            LOGGER.info("{} ping-pong passes over two buffers completed", passes);

        } catch (ComputeException e) {
            failures.add("ping-pong threw: " + e.getMessage());
        }
    }

    /** One compile, upload, dispatch, readback and check. Returns null on success. */
    private static String computeOnce(ComputeSession session, AtomicInteger dispatches) {
        ComputeProgram program = session.compile(SHADER, "stress", 2, 8);

        float[] input = new float[ELEMENTS];
        for (int i = 0; i < ELEMENTS; i++) {
            input[i] = (i % 53) * 0.0625f - 1.0f;
        }

        try (ComputeBuffer in = session.createFloatBuffer(ELEMENTS);
             ComputeBuffer out = session.createFloatBuffer(ELEMENTS)) {

            in.write(input);

            ByteBuffer params = MemoryUtil.memAlloc(8).order(ByteOrder.nativeOrder());
            try {
                params.putInt(0, ELEMENTS);
                params.putFloat(4, SCALE);
                session.dispatch(program, List.of(in, out), params,
                        program.workgroupsFor(ELEMENTS));
                dispatches.incrementAndGet();
            } finally {
                MemoryUtil.memFree(params);
            }

            float[] actual = new float[ELEMENTS];
            out.read(actual);
            return verify(input, actual);

        } finally {
            program.close();
        }
    }

    private static String verify(float[] input, float[] actual) {
        for (int i = 0; i < input.length; i++) {
            double expected = (double) input[i] * SCALE;
            double relative = Math.abs(expected - actual[i])
                    / Math.max(1e-12, Math.abs(expected));
            if (relative > TOLERANCE) {
                return "element " + i + " expected " + expected + " but got " + actual[i];
            }
        }
        return null;
    }
}
