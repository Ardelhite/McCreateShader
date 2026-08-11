package com.novacraftshader.headless;

import com.novacraftshader.api.ComputeBuffer;
import com.novacraftshader.api.ComputeException;
import com.novacraftshader.api.ComputeProgram;
import com.novacraftshader.api.ComputeSession;
import com.novacraftshader.api.ComputeSupport;
import com.novacraftshader.api.NovaCraftShaderCompute;
import org.lwjgl.system.MemoryUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

/**
 * Uses the public API exactly as another mod would.
 *
 * <p>Phase 2 asks that a third-party mod be able to run compute work depending
 * on nothing but this API. Nothing here reaches past {@code com.novacraftshader.api}
 * -- no internal classes, no Vulkan handles, no LWJGL beyond an ordinary byte
 * buffer for push constants. If this compiles and runs, the API is sufficient.
 *
 * <p>It also checks that mistakes are rejected. An API that only works when
 * used correctly is half an API; the failure messages are what a consumer will
 * actually spend their time reading.
 */
final class PublicApiCheck {

    private static final Logger LOGGER = LoggerFactory.getLogger(PublicApiCheck.class);

    private static final String SHADER = """
            #version 450
            layout(local_size_x = 64) in;
            layout(std430, binding = 0) readonly buffer In { float a[]; };
            layout(std430, binding = 1) writeonly buffer Out { float b[]; };
            layout(push_constant) uniform Params { uint count; float bias; } params;
            void main() {
                uint i = gl_GlobalInvocationID.x;
                if (i >= params.count) return;
                b[i] = a[i] * a[i] + params.bias;
            }
            """;

    private static final int COUNT = 4096;
    private static final float BIAS = 0.25f;
    private static final double TOLERANCE = 1e-5;

    private PublicApiCheck() {}

    /**
     * @param passed        whether the API behaved
     * @param detail        one-line summary
     * @param support       what the API reported about this machine
     * @param workgroupSize the local size it read from the shader
     * @param rejections    mistakes that were correctly refused
     * @param leakReport    what the session held after its work was closed
     */
    record Result(boolean passed, String detail, String support, String workgroupSize,
                  List<String> rejections, String leakReport) {

        static Result failure(String detail) {
            return new Result(false, detail, null, null, List.of(), null);
        }
    }

    static Result run() {
        ComputeSupport support = NovaCraftShaderCompute.support();
        LOGGER.info("Public API reports: {}", support);
        if (!support.isUsable()) {
            return Result.failure("support() says compute is unavailable: " + support.detail());
        }

        try (ComputeSession session = NovaCraftShaderCompute.open("headless-api-check")) {
            ComputeProgram program = session.compile(SHADER, "square-plus-bias", 2, 8);

            float[] input = new float[COUNT];
            for (int i = 0; i < COUNT; i++) {
                input[i] = (i % 97) * 0.03125f - 1.5f;
            }

            List<String> rejections = new java.util.ArrayList<>();
            try (ComputeBuffer in = session.createFloatBuffer(COUNT);
                 ComputeBuffer out = session.createFloatBuffer(COUNT)) {

                in.write(input);

                ByteBuffer params = MemoryUtil.memAlloc(8).order(ByteOrder.nativeOrder());
                try {
                    params.putInt(0, COUNT);
                    params.putFloat(4, BIAS);
                    session.dispatch(program, List.of(in, out), params,
                            program.workgroupsFor(COUNT));
                } finally {
                    MemoryUtil.memFree(params);
                }

                float[] actual = new float[COUNT];
                out.read(actual);

                for (int i = 0; i < COUNT; i++) {
                    double expected = (double) input[i] * input[i] + BIAS;
                    double relative = Math.abs(expected - actual[i])
                            / Math.max(1e-12, Math.abs(expected));
                    if (relative > TOLERANCE) {
                        return Result.failure("Element " + i + " expected " + expected
                                + " but the API returned " + actual[i] + ".");
                    }
                }

                Rejections outcome = checkRejections(session, program, in, out);
                if (!outcome.accepted().isEmpty()) {
                    return Result.failure("The API accepted misuse it should refuse: "
                            + outcome.accepted());
                }
                rejections.addAll(outcome.rejected());
            }

            String leaks = session.usage().toString();
            LOGGER.info("Session usage after closing its resources: {}", leaks);

            return new Result(true,
                    COUNT + " elements computed through the public API alone; "
                            + rejections.size() + " misuse(s) correctly rejected.",
                    support.toString(), program.workgroupSize(), rejections, leaks);

        } catch (ComputeException e) {
            LOGGER.error("Public API check failed", e);
            return Result.failure("The API threw: " + e.getMessage());
        }
    }

    /**
     * Misuse that was refused, and misuse that slipped through.
     *
     * @param rejected descriptions of mistakes correctly refused
     * @param accepted scenarios the API wrongly allowed; must be empty
     */
    private record Rejections(List<String> rejected, List<String> accepted) {
    }

    /** Confirm that the obvious mistakes are refused with a useful message. */
    private static Rejections checkRejections(ComputeSession session, ComputeProgram program,
                                              ComputeBuffer in, ComputeBuffer out) {
        List<String> rejected = new java.util.ArrayList<>();
        List<String> accepted = new java.util.ArrayList<>();

        record Scenario(String name, Runnable attempt) {}
        List<Scenario> scenarios = List.of(
                new Scenario("too few buffers bound",
                        () -> session.dispatch(program, List.of(in), null, 1)),
                new Scenario("push constants omitted",
                        () -> session.dispatch(program, List.of(in, out), null, 1)),
                new Scenario("shader layout disagrees with the declaration",
                        () -> session.compile(SHADER, "wrong-layout", 3, 8)),
                new Scenario("buffer of zero size",
                        () -> session.createBuffer(0)));

        for (Scenario scenario : scenarios) {
            try {
                scenario.attempt().run();
                // Reaching here means the API allowed something it should not.
                LOGGER.error("NOT rejected - {}: the API accepted a mistake it should refuse",
                        scenario.name());
                accepted.add(scenario.name());
            } catch (ComputeException e) {
                LOGGER.info("Correctly rejected - {}: {}", scenario.name(), e.getMessage());
                rejected.add(scenario.name() + ": " + e.getMessage());
            }
        }

        return new Rejections(rejected, accepted);
    }
}
