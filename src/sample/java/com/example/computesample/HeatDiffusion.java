package com.example.computesample;

import com.novacraftshader.api.ComputeBuffer;
import com.novacraftshader.api.ComputeProgram;
import com.novacraftshader.api.ComputeSession;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

/**
 * A worked example: one-dimensional heat diffusion on the GPU.
 *
 * <p>Chosen because it is the shape most real compute work takes -- a step
 * applied repeatedly, each pass reading the previous result. That means the
 * interesting parts are exercised: two buffers swapped between passes, push
 * constants changing per pass, and a result that is wrong in an obvious way if
 * any of the synchronisation is missing.
 *
 * <p>Nothing here imports anything but {@code com.novacraftshader.api}. There
 * is no Minecraft in this class either, so the numerical part can be tested
 * without starting a game.
 */
public final class HeatDiffusion {

    /**
     * Each cell moves a fraction of the way towards the average of its
     * neighbours. The ends are held fixed, which gives the steady state a shape
     * that is easy to check: a straight line between the two boundary values.
     */
    private static final String SHADER = """
            #version 450
            layout(local_size_x = 64) in;

            layout(std430, binding = 0) readonly buffer Previous { float previous[]; };
            layout(std430, binding = 1) writeonly buffer Next { float next[]; };

            layout(push_constant) uniform Params {
                uint count;
                float rate;
            } params;

            void main() {
                uint i = gl_GlobalInvocationID.x;
                if (i >= params.count) {
                    return;
                }

                // Boundaries are fixed; they are what drives the whole thing.
                if (i == 0u || i == params.count - 1u) {
                    next[i] = previous[i];
                    return;
                }

                float neighbours = 0.5 * (previous[i - 1u] + previous[i + 1u]);
                next[i] = previous[i] + params.rate * (neighbours - previous[i]);
            }
            """;

    private static final int STORAGE_BUFFERS = 2;
    private static final int PUSH_CONSTANT_BYTES = 8;

    private final ComputeSession session;
    private final ComputeProgram program;

    /**
     * @param session an open session; this does not take ownership of it
     */
    public HeatDiffusion(ComputeSession session) {
        this.session = session;
        this.program = session.compile(SHADER, "heat-diffusion",
                STORAGE_BUFFERS, PUSH_CONSTANT_BYTES);
    }

    /** Workgroup size the shader declared, read back from the compiled binary. */
    public String workgroupSize() {
        return program.workgroupSize();
    }

    /**
     * Run the diffusion.
     *
     * @param initial initial temperatures; the first and last are held fixed
     * @param passes  how many steps to run
     * @param rate    how far each cell moves towards its neighbours per step
     * @return the temperatures after the last pass
     */
    public float[] run(float[] initial, int passes, float rate) {
        int count = initial.length;

        // Two buffers swapped between passes. A single buffer would have every
        // invocation reading cells its neighbours are simultaneously writing.
        try (ComputeBuffer front = session.createFloatBuffer(count);
             ComputeBuffer back = session.createFloatBuffer(count)) {

            front.write(initial);
            // The boundary cells are copied through by the shader, but the
            // interior of the back buffer is never read before it is written.
            back.write(initial);

            ByteBuffer params = ByteBuffer.allocateDirect(PUSH_CONSTANT_BYTES)
                    .order(ByteOrder.nativeOrder());
            params.putInt(0, count);
            params.putFloat(4, rate);

            ComputeBuffer source = front;
            ComputeBuffer destination = back;

            for (int pass = 0; pass < passes; pass++) {
                session.dispatch(program, List.of(source, destination), params,
                        program.workgroupsFor(count));

                ComputeBuffer swap = source;
                source = destination;
                destination = swap;
            }

            float[] result = new float[count];
            // After the last swap, the newest data is in what is now the source.
            source.read(result);
            return result;
        }
    }

    /**
     * Check a result against what diffusion should produce.
     *
     * <p>Not a full numerical comparison. It asserts the properties that break
     * if the GPU work is wrong: boundaries untouched, no value outside the range
     * the inputs span, and the interior monotonic between the two ends.
     *
     * @return null when the result looks right, or what is wrong with it
     */
    public static String check(float[] initial, float[] result) {
        if (result.length != initial.length) {
            return "expected " + initial.length + " values but got " + result.length;
        }

        float low = Math.min(initial[0], initial[initial.length - 1]);
        float high = Math.max(initial[0], initial[initial.length - 1]);

        if (result[0] != initial[0] || result[result.length - 1] != initial[initial.length - 1]) {
            return "the fixed boundaries moved: " + initial[0] + " -> " + result[0] + " and "
                    + initial[initial.length - 1] + " -> " + result[result.length - 1];
        }

        for (int i = 0; i < result.length; i++) {
            if (Float.isNaN(result[i])) {
                return "value " + i + " is NaN";
            }
            if (result[i] < low - 1e-3f || result[i] > high + 1e-3f) {
                return "value " + i + " is " + result[i] + ", outside the boundary range ["
                        + low + ", " + high + "]";
            }
        }

        // Diffusion between two fixed ends can only smooth the profile, so a
        // reversal means neighbouring cells were read at different times.
        boolean ascending = initial[initial.length - 1] >= initial[0];
        for (int i = 1; i < result.length; i++) {
            float delta = result[i] - result[i - 1];
            if (ascending ? delta < -1e-3f : delta > 1e-3f) {
                return "the profile is not monotonic at " + i + " (" + result[i - 1]
                        + " then " + result[i] + "), which means passes overlapped";
            }
        }

        return null;
    }

    /** Release the program. The session is the caller's to close. */
    public void close() {
        program.close();
    }
}
