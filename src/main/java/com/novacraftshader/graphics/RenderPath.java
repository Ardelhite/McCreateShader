package com.novacraftshader.graphics;

import net.minecraft.client.renderer.RenderType;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The point where a Vulkan renderer would take terrain drawing from Minecraft.
 *
 * <p>Held apart from the mixin that calls it so that this class is ordinary
 * code: it can be read, called and reasoned about without knowing anything
 * about class transformation, and the mixin stays a two-line forwarder. It also
 * means the state survives the mixin not being applied at all, which is the
 * default -- {@link #isIntercepting()} then answers false and every count stays
 * at zero, which is a truthful description of a game this mod has not touched.
 *
 * <p>What this does at this phase is observe and, on request, suppress. Nothing
 * draws terrain with Vulkan yet; the Vulkan-to-OpenGL bridge that would have to
 * carry it costs 17 ms at 2560x1440, which is more than a frame. Suppression
 * exists because it is the one thing that proves the interception point is
 * real: a pass that can be withheld from OpenGL is a pass another renderer
 * could own.
 */
public final class RenderPath {

    /** Set by the mixin plugin when it lets the render mixins through. */
    private static volatile boolean intercepting;

    /** Passes seen since the last reset, in the order they first appeared. */
    private static final Map<String, AtomicLong> passCounts = new LinkedHashMap<>();

    /** Passes the caller has asked to withhold from Minecraft's renderer. */
    private static final Map<String, Boolean> suppressed = new LinkedHashMap<>();

    private static final AtomicLong suppressedCalls = new AtomicLong();

    /**
     * When set, every GL draw the mirrors already captured is withheld: the
     * game walks its render loop (visible lists, matrices, mesh uploads all
     * still happen) but the shadow context stops rasterising the world. This
     * is the pre-frontend form of "GL 描画を外す" -- the B5 gate's condition
     * -- and is only meaningful while a replacement backend presents.
     */
    private static volatile boolean suppressMirrored;

    private RenderPath() {}

    /** Called by the mixin plugin, once, before any mixin is applied. */
    public static void markIntercepting() {
        intercepting = true;
    }

    /**
     * Whether the render mixins were applied this launch.
     *
     * <p>False means Minecraft's renderer is running unmodified, not that
     * interception is merely idle.
     */
    public static boolean isIntercepting() {
        return intercepting;
    }

    /**
     * A terrain pass is about to be drawn.
     *
     * <p>Called from the mixin on the render thread, once per pass per frame.
     *
     * @param type the pass Minecraft is about to draw
     * @return true when Minecraft should skip it
     */
    public static boolean beginSectionLayer(RenderType type) {
        String name = name(type);
        count(name);
        if (suppressMirrored || Boolean.TRUE.equals(suppressed.get(name))) {
            suppressedCalls.incrementAndGet();
            return true;
        }
        return false;
    }

    /** Whether mirrored GL draws (terrain, sodium, immediate) are withheld. */
    public static boolean isMirroredSuppressed() {
        return suppressMirrored;
    }

    /** A mirrored sodium/immediate draw is about to run; withhold it? */
    public static boolean suppressMirroredDraw() {
        if (suppressMirrored) {
            suppressedCalls.incrementAndGet();
            return true;
        }
        return false;
    }

    /** Withhold a pass from Minecraft's renderer, or hand it back. */
    public static synchronized void suppress(String pass, boolean withhold) {
        if ("mirrored".equals(pass)) {
            suppressMirrored = withhold;
            return;
        }
        if (withhold) {
            suppressed.put(pass, true);
        } else {
            suppressed.remove(pass);
        }
    }

    /** Stop withholding anything. */
    public static synchronized void clearSuppression() {
        suppressed.clear();
    }

    /** Forget the counts, so a measurement can start from a known point. */
    public static synchronized void resetCounts() {
        passCounts.clear();
        suppressedCalls.set(0);
    }

    /**
     * What has been seen so far.
     *
     * @param intercepting     whether the mixins were applied at all
     * @param passes           pass name to how many times it was reached
     * @param suppressedPasses passes currently withheld
     * @param suppressedCalls  how many draws have been withheld since the reset
     * @param summary          one line fit for a log
     */
    public record Report(boolean intercepting,
                         Map<String, Long> passes,
                         java.util.List<String> suppressedPasses,
                         long suppressedCalls,
                         String summary) {
    }

    /** A snapshot fit for the TestController to return. */
    public static synchronized Report report() {
        Map<String, Long> passes = new LinkedHashMap<>();
        passCounts.forEach((name, count) -> passes.put(name, count.get()));

        return new Report(intercepting, passes,
                java.util.List.copyOf(suppressed.keySet()), suppressedCalls.get(),
                summarise(passes));
    }

    // ---- internals ----

    private static synchronized void count(String name) {
        passCounts.computeIfAbsent(name, key -> new AtomicLong()).incrementAndGet();
    }

    /**
     * The short name of a pass: {@code solid}, {@code translucent} and so on.
     *
     * <p>{@code RenderType.toString()} renders the whole composite state, which
     * runs to a couple of hundred characters and embeds the identity hash of a
     * shader lambda. Those hashes change every launch, so using the full string
     * as a key would make two runs of the same scene disagree on the names of
     * the passes they saw. The leading {@code RenderType[<name>:} is the part
     * that is stable and the part a test asks for by.
     */
    private static String name(RenderType type) {
        String raw;
        try {
            raw = String.valueOf(type);
        } catch (Throwable t) {
            return "unknown";
        }

        int open = raw.indexOf('[');
        int colon = raw.indexOf(':', open + 1);
        if (open < 0 || colon < 0) {
            return raw;
        }
        return raw.substring(open + 1, colon);
    }

    private static String summarise(Map<String, Long> passes) {
        if (!intercepting) {
            return "The render mixins were not applied. Minecraft is drawing with "
                    + "the bytecode it shipped; start with "
                    + "-Dnovacraftshader.render.intercept=true to change that.";
        }
        if (passes.isEmpty()) {
            return "The render mixins are applied but no terrain pass has reached "
                    + "them. Either no world is loaded, or something else replaced "
                    + "Minecraft's terrain renderer before this injection point.";
        }
        return "Reached " + passes.size() + " terrain pass(es): " + passes.keySet();
    }
}
