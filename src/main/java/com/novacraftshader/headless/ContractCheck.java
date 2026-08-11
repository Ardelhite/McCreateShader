package com.novacraftshader.headless;

import com.novacraftshader.core.ComputePipeline;
import com.novacraftshader.core.ShaderCompiler;
import com.novacraftshader.core.SpirvReflection;
import com.novacraftshader.core.VulkanContext;
import org.lwjgl.util.shaderc.Shaderc;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;

/**
 * Checks that the SPIR-V reflector actually catches a broken binding contract.
 *
 * <p>A check that never fires is indistinguishable from no check at all. This
 * compiles a shader whose layout is known, then asks the pipeline layer to
 * accept it under several deliberately wrong declarations. Each one must be
 * rejected, and the correct declaration must be accepted.
 *
 * <p>The specific mistakes here are the ones that are silent at runtime: a
 * miscounted buffer leaves a descriptor unwritten and reading zeros, and a
 * missing push constant range leaves the shader with whatever was there before.
 */
final class ContractCheck {

    private static final Logger LOGGER = LoggerFactory.getLogger(ContractCheck.class);

    /** Two storage buffers at bindings 0 and 1, and an 8-byte push constant block. */
    private static final String SHADER = """
            #version 450
            layout(local_size_x = 32) in;
            layout(std430, binding = 0) readonly buffer In { float a[]; };
            layout(std430, binding = 1) writeonly buffer Out { float b[]; };
            layout(push_constant) uniform Params { uint count; float scale; } params;
            void main() {
                uint i = gl_GlobalInvocationID.x;
                if (i >= params.count) return;
                b[i] = a[i] * params.scale;
            }
            """;

    private ContractCheck() {}

    /**
     * The outcome of one expectation.
     *
     * @param scenario what was declared
     * @param expected whether it should have been rejected
     * @param rejected whether it was
     * @param reason   the rejection message, or null when accepted
     */
    record Case(String scenario, boolean expected, boolean rejected, String reason) {

        boolean asExpected() {
            return expected == rejected;
        }
    }

    /**
     * @param passed    whether every expectation held
     * @param detail    one-line summary
     * @param reflected what the reflector read out of the shader
     * @param cases     each expectation and its outcome
     */
    record Result(boolean passed, String detail, String reflected, List<Case> cases) {
    }

    static Result run(VulkanContext context) {
        ShaderCompiler compiler = context == null ? null : context.shaderCompiler();
        if (compiler == null) {
            return new Result(false, "shaderc is unavailable", null, List.of());
        }

        ShaderCompiler.Result compiled = compiler.compile(
                SHADER, Shaderc.shaderc_compute_shader, "contract-check.comp", "main");
        if (!compiled.isSuccess()) {
            return new Result(false, "test shader did not compile: " + compiled.error(),
                    null, List.of());
        }

        var reflected = SpirvReflection.reflect(compiled.spirv());
        if (reflected.isEmpty()) {
            return new Result(false, "reflection could not read the test shader",
                    null, List.of());
        }
        SpirvReflection.Contract contract = reflected.get();
        String description = contract.storageBuffers() + ", push constants="
                + contract.hasPushConstants() + ", local size="
                + contract.describeLocalSize();
        LOGGER.info("Reflected test shader: {}", description);

        List<Case> cases = new ArrayList<>();
        cases.add(check("correct: 2 buffers, 8 push constant bytes",
                compiled.spirv(), 2, 8, "main", false));
        cases.add(check("too few buffers declared (1 of 2)",
                compiled.spirv(), 1, 8, "main", true));
        cases.add(check("too many buffers declared (3 of 2)",
                compiled.spirv(), 3, 8, "main", true));
        cases.add(check("push constants omitted",
                compiled.spirv(), 2, 0, "main", true));
        cases.add(check("wrong entry point",
                compiled.spirv(), 2, 8, "notMain", true));

        List<Case> wrong = cases.stream().filter(c -> !c.asExpected()).toList();
        if (wrong.isEmpty()) {
            return new Result(true,
                    cases.size() + " contract expectation(s) held; the reflector rejects "
                            + "mismatched declarations and accepts correct ones.",
                    description, cases);
        }

        return new Result(false,
                wrong.size() + " of " + cases.size() + " contract expectation(s) failed: "
                        + wrong.stream().map(Case::scenario).toList(),
                description, cases);
    }

    private static Case check(String scenario, byte[] spirv, int buffers,
                              int pushConstantSize, String entryPoint, boolean expectRejection) {
        String reason = ComputePipeline.checkContract(spirv, buffers, pushConstantSize, entryPoint);
        Case result = new Case(scenario, expectRejection, reason != null, reason);
        if (!result.asExpected()) {
            LOGGER.error("Contract expectation failed - {}: expected {}, got {}",
                    scenario, expectRejection ? "rejection" : "acceptance",
                    reason == null ? "acceptance" : "rejection (" + reason + ")");
        }
        return result;
    }
}
