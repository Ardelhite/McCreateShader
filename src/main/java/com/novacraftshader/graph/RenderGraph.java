package com.novacraftshader.graph;

import org.lwjgl.vulkan.VkCommandBuffer;

import java.util.ArrayList;
import java.util.List;

/**
 * The declared structure of one frame: named passes recorded in order.
 *
 * <p>This is the seed of the plan's Render Graph (mac_metal_plan §5), grown
 * from what the presenter actually needs today rather than designed in the
 * abstract. What it already provides:
 *
 * <ul>
 *   <li><b>Declaration before execution.</b> The frame's passes are assembled
 *       as data, then recorded. A backend other than Vulkan -- the Native
 *       Metal encoder this plan is heading toward -- gets the same list and
 *       decides its own encoder boundaries.</li>
 *   <li><b>One place for pass instrumentation.</b> Per-pass CPU record time is
 *       measured here, and pass names are the debug labels the plan asks
 *       for.</li>
 * </ul>
 *
 * <p>What it deliberately does not do yet: dependency-derived ordering,
 * transient resource lifetimes and barrier derivation. Today every pass reads
 * and writes the single frame target in declaration order, so the declared
 * order <em>is</em> the dependency order; the richer graph earns its way in
 * when a second render target exists to schedule around.
 */
public final class RenderGraph {

    /** Records one pass into the frame's command buffer. */
    public interface Recorder {
        void record(VkCommandBuffer commandBuffer);
    }

    /** Called after each pass records; the GPU-timing hook. */
    public interface PassHook {
        void afterPass(int index, VkCommandBuffer commandBuffer);
    }

    /** How long a pass took to record on the CPU. */
    public record PassTiming(String name, double cpuMillis) {}

    private record Pass(String name, Recorder recorder) {}

    private final List<Pass> passes = new ArrayList<>();

    /** Declare the next pass. Order of declaration is order of execution. */
    public RenderGraph pass(String name, Recorder recorder) {
        passes.add(new Pass(name, recorder));
        return this;
    }

    /** Record every declared pass, returning what each cost on the CPU. */
    public List<PassTiming> record(VkCommandBuffer commandBuffer) {
        return record(commandBuffer, null);
    }

    /** As above, invoking {@code hook} after each pass records. */
    public List<PassTiming> record(VkCommandBuffer commandBuffer, PassHook hook) {
        List<PassTiming> timings = new ArrayList<>(passes.size());
        for (int i = 0; i < passes.size(); i++) {
            Pass pass = passes.get(i);
            long started = System.nanoTime();
            pass.recorder.record(commandBuffer);
            if (hook != null) {
                hook.afterPass(i, commandBuffer);
            }
            timings.add(new PassTiming(pass.name,
                    (System.nanoTime() - started) / 1_000_000.0));
        }
        return timings;
    }

    /** The declared pass names, in execution order. */
    public List<String> passNames() {
        List<String> names = new ArrayList<>(passes.size());
        for (Pass pass : passes) {
            names.add(pass.name);
        }
        return names;
    }

    public int passCount() {
        return passes.size();
    }
}
