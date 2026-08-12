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
 * <p>Plan B1: passes may declare the resources they read and write. From
 * those declarations the graph derives the hazard barriers -- when a pass
 * reads a resource another pass wrote, the backend's {@link BarrierEmitter}
 * is invoked once, right before the reader records -- and computes each
 * resource's first-use/last-use lifetime, which is what transient aliasing
 * will consume when a second render target exists. Passes without
 * declarations keep today's behaviour: declaration order is execution order
 * either way (reordering earns its way in with the second target too).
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

    /**
     * A named frame resource. Transient resources live only within the frame
     * -- the depth buffer is the canonical one (memoryless on Apple GPUs);
     * their computed lifetimes are the input to future aliasing.
     */
    public static final class ResourceHandle {
        final String name;
        final boolean transientLifetime;
        int firstUse = -1;
        int lastUse = -1;
        int lastWriter = -1;
        boolean barrierEmitted;

        private ResourceHandle(String name, boolean transientLifetime) {
            this.name = name;
            this.transientLifetime = transientLifetime;
        }

        public String name() {
            return name;
        }
    }

    /**
     * Emits one hazard transition for the backend: {@code resource} was
     * written by {@code fromPass} and is about to be read by {@code toPass}.
     */
    public interface BarrierEmitter {
        void emit(ResourceHandle resource, String fromPass, String toPass,
                  VkCommandBuffer commandBuffer);
    }

    private static final ResourceHandle[] NONE = new ResourceHandle[0];

    private record Pass(String name, ResourceHandle[] reads,
                        ResourceHandle[] writes, Recorder recorder) {}

    private final List<Pass> passes = new ArrayList<>();
    private final List<ResourceHandle> resources = new ArrayList<>();
    private BarrierEmitter barrierEmitter;

    /** Declare a frame-lifetime resource the passes will reference. */
    public ResourceHandle resource(String name) {
        ResourceHandle handle = new ResourceHandle(name, false);
        resources.add(handle);
        return handle;
    }

    /** As above, but scoped strictly to this frame (aliasing candidate). */
    public ResourceHandle transientResource(String name) {
        ResourceHandle handle = new ResourceHandle(name, true);
        resources.add(handle);
        return handle;
    }

    /** The backend's barrier hook; derived hazards call it during record. */
    public RenderGraph barriers(BarrierEmitter emitter) {
        this.barrierEmitter = emitter;
        return this;
    }

    /** Declare the next pass. Order of declaration is order of execution. */
    public RenderGraph pass(String name, Recorder recorder) {
        passes.add(new Pass(name, NONE, NONE, recorder));
        return this;
    }

    /** Declare the next pass with its resource accesses. */
    public RenderGraph pass(String name, ResourceHandle[] reads,
                            ResourceHandle[] writes, Recorder recorder) {
        passes.add(new Pass(name, reads, writes, recorder));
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
            // Derived hazards: a read after a write gets exactly one barrier,
            // emitted here rather than hand-placed inside a pass body.
            for (ResourceHandle read : pass.reads()) {
                touch(read, i);
                if (read.lastWriter >= 0 && !read.barrierEmitted
                        && barrierEmitter != null) {
                    barrierEmitter.emit(read,
                            passes.get(read.lastWriter).name(), pass.name(),
                            commandBuffer);
                    read.barrierEmitted = true;
                }
            }
            for (ResourceHandle write : pass.writes()) {
                touch(write, i);
                write.lastWriter = i;
                write.barrierEmitted = false;
            }
            pass.recorder.record(commandBuffer);
            if (hook != null) {
                hook.afterPass(i, commandBuffer);
            }
            timings.add(new PassTiming(pass.name,
                    (System.nanoTime() - started) / 1_000_000.0));
        }
        return timings;
    }

    private static void touch(ResourceHandle resource, int passIndex) {
        if (resource.firstUse < 0) {
            resource.firstUse = passIndex;
        }
        resource.lastUse = passIndex;
    }

    /**
     * Each declared resource's computed lifetime as
     * {@code name -> "firstPass..lastPass (transient)"}, for the report and
     * as the seed of transient aliasing.
     */
    public java.util.Map<String, String> resourceLifetimes() {
        java.util.Map<String, String> lifetimes = new java.util.LinkedHashMap<>();
        for (ResourceHandle resource : resources) {
            String range = resource.firstUse < 0 ? "unused"
                    : passes.get(resource.firstUse).name() + ".."
                            + passes.get(resource.lastUse).name();
            lifetimes.put(resource.name,
                    range + (resource.transientLifetime ? " (transient)" : ""));
        }
        return lifetimes;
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
