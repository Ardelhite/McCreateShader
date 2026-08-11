package com.novacraftshader.api;

import com.novacraftshader.core.ComputePipeline;
import com.novacraftshader.core.SpirvReflection;

/**
 * A compiled compute shader and the pipeline built from it.
 *
 * <p>The binding layout stated when this was created has already been checked
 * against the compiled binary, so a program that exists is one whose Java-side
 * declaration and shader agree. Getting that wrong used to produce a run that
 * completed successfully and returned zeros.
 *
 * <p>Not thread-safe, and owned by the session that created it.
 */
public final class ComputeProgram implements AutoCloseable {

    private final ComputeSession session;
    private final ComputePipeline pipeline;
    private final String name;
    private final int storageBuffers;
    private final int pushConstantSize;
    private final SpirvReflection.Contract contract;

    private boolean closed;

    ComputeProgram(ComputeSession session, ComputePipeline pipeline, String name,
                   int storageBuffers, int pushConstantSize,
                   SpirvReflection.Contract contract) {
        this.session = session;
        this.pipeline = pipeline;
        this.name = name;
        this.storageBuffers = storageBuffers;
        this.pushConstantSize = pushConstantSize;
        this.contract = contract;
    }

    public String name() {
        return name;
    }

    /** How many storage buffers this program binds. */
    public int storageBuffers() {
        return storageBuffers;
    }

    /** Push constant bytes, or 0 when the shader declares none. */
    public int pushConstantSize() {
        return pushConstantSize;
    }

    /**
     * Workgroup size read from the shader, as "x by y by z".
     *
     * <p>Worth consulting rather than assuming: the number of workgroups to
     * dispatch depends on it, and it lives in the shader source.
     */
    public String workgroupSize() {
        return contract == null ? "unknown" : contract.describeLocalSize();
    }

    /** Invocations per workgroup, or 0 when the shader did not declare a size. */
    public int workgroupInvocations() {
        return contract == null ? 0 : contract.workgroupInvocations();
    }

    /**
     * Workgroups needed to give every element one invocation.
     *
     * <p>Rounds up, so the last group runs past the end of the data. A shader
     * has to bound-check for that, which is why the count is worth computing
     * here rather than at each call site.
     *
     * @param elements how many elements there are to process
     */
    public int workgroupsFor(int elements) {
        int perGroup = workgroupInvocations();
        if (perGroup <= 0) {
            throw new ComputeException("Shader '" + name + "' declares no local size, so the "
                    + "number of workgroups cannot be derived. Dispatch explicitly.");
        }
        return (elements + perGroup - 1) / perGroup;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        session.forget(this);
        pipeline.close();
    }

    ComputePipeline pipeline() {
        return pipeline;
    }

    void requireOpen() {
        if (closed) {
            throw new ComputeException("Program '" + name + "' has been closed.");
        }
    }
}
