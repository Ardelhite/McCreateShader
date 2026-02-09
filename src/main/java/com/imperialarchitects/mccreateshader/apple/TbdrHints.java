package com.imperialarchitects.mccreateshader.apple;

import com.imperialarchitects.mccreateshader.config.MccsConfig;
import com.imperialarchitects.mccreateshader.core.GLCapabilities;
import com.imperialarchitects.mccreateshader.core.PlatformDetector;
import com.imperialarchitects.mccreateshader.rendering.chunk.RenderSection;
import com.mojang.logging.LogUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL43;
import org.slf4j.Logger;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Tile-Based Deferred Rendering (TBDR) optimization hints for Apple GPU.
 *
 * Apple GPU architecture (M1/M2/M3/M4) uses a tile-based deferred renderer
 * where the screen is divided into small tiles (typically 32x32 pixels).
 * Each tile is rendered independently in on-chip tile memory, which is
 * extremely fast but has limited capacity.
 *
 * Key optimizations:
 * 1. Front-to-back rendering order for opaque geometry:
 *    - Enables early-Z rejection within each tile
 *    - Rejected fragments never execute the fragment shader
 *    - Can reduce fragment shader invocations by 50-70% in dense scenes
 *
 * 2. Minimize render target switches:
 *    - FBO changes flush all pending tile work
 *    - Batch all draws to the same FBO before switching
 *
 * 3. Avoid unnecessary load/store of tile memory:
 *    - Use GL_INVALIDATE_FRAMEBUFFER when possible
 *    - Clear framebuffers instead of loading previous content
 *
 * 4. Minimize alpha test / discard usage:
 *    - discard in fragment shader prevents early-Z optimization
 *    - Render opaque first, then cutout, then translucent
 *
 * These hints are beneficial on all tile-based GPUs (Apple, Qualcomm, Mali)
 * but are tuned for Apple Silicon's specific tile size and capabilities.
 */
public final class TbdrHints {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final TbdrHints INSTANCE = new TbdrHints();

    /** Apple GPU typical tile size in pixels. */
    private static final int TILE_SIZE = 32;

    /** Whether TBDR optimizations are active. */
    private boolean active = false;

    /** Whether glInvalidateFramebuffer is available (GL 4.3+ or ARB_invalidate_subdata). */
    private boolean hasInvalidateFramebuffer = false;

    /** Statistics. */
    private final AtomicLong framesSorted = new AtomicLong(0);
    private final AtomicLong fragmentsSavedEstimate = new AtomicLong(0);

    private TbdrHints() {}

    public static TbdrHints getInstance() {
        return INSTANCE;
    }

    /**
     * Initialize TBDR hints. Called after GL context and platform detection.
     */
    public void initialize() {
        active = PlatformDetector.isAppleSilicon()
                && MccsConfig.APPLE_SILICON.enableTbdrOptimization.get();

        if (active) {
            // glInvalidateFramebuffer requires GL 4.3 or ARB_invalidate_subdata
            // On macOS GL 4.1, this is typically not available, but some
            // translation layers (MoltenVK) may expose it
            hasInvalidateFramebuffer = GLCapabilities.isVersionAtLeast(4, 3)
                    || hasExtension("GL_ARB_invalidate_subdata");

            LOGGER.info("TBDR hints enabled for Apple Silicon GPU (invalidateFBO={})",
                    hasInvalidateFramebuffer);
        }
    }

    private static boolean hasExtension(String name) {
        try {
            int numExtensions = GL11.glGetInteger(GL30.GL_NUM_EXTENSIONS);
            for (int i = 0; i < numExtensions; i++) {
                if (name.equals(GL30.glGetStringi(GL11.GL_EXTENSIONS, i))) {
                    return true;
                }
            }
        } catch (Exception e) {
            // Ignore
        }
        return false;
    }

    /**
     * Sort render sections front-to-back relative to the camera position.
     * This enables early-Z rejection on the tile-based GPU.
     *
     * Only sorts opaque geometry — translucent must remain back-to-front.
     *
     * @param sections mutable list of sections to sort
     * @param cameraX camera X position
     * @param cameraY camera Y position
     * @param cameraZ camera Z position
     */
    public void sortFrontToBack(List<RenderSection> sections,
                                 double cameraX, double cameraY, double cameraZ) {
        if (!active || !MccsConfig.APPLE_SILICON.enableFrontToBackSorting.get()) return;
        if (sections.size() <= 1) return;

        // Compute distances and sort ascending (front-to-back)
        // Use array-based sort for cache friendliness
        int size = sections.size();
        double[] distances = new double[size];
        for (int i = 0; i < size; i++) {
            distances[i] = sections.get(i).distanceToSq(cameraX, cameraY, cameraZ);
        }

        // Simple insertion sort for small lists (typically < 1000 sections)
        // Avoids object allocation of Comparator-based sort
        Integer[] indices = new Integer[size];
        for (int i = 0; i < size; i++) indices[i] = i;
        Arrays.sort(indices, (a, b) -> Double.compare(distances[a], distances[b]));

        // Reorder in-place using sorted indices
        RenderSection[] sorted = new RenderSection[size];
        for (int i = 0; i < size; i++) {
            sorted[i] = sections.get(indices[i]);
        }
        for (int i = 0; i < size; i++) {
            sections.set(i, sorted[i]);
        }

        framesSorted.incrementAndGet();
    }

    /**
     * Sort an array of squared distances and return the sorted permutation indices.
     * Used for sorting any distance-based rendering order.
     *
     * @param distancesSq array of squared distances
     * @return permutation indices that would sort the array ascending
     */
    public static int[] sortPermutation(double[] distancesSq) {
        int n = distancesSq.length;
        Integer[] indices = new Integer[n];
        for (int i = 0; i < n; i++) indices[i] = i;
        Arrays.sort(indices, (a, b) -> Double.compare(distancesSq[a], distancesSq[b]));

        int[] result = new int[n];
        for (int i = 0; i < n; i++) result[i] = indices[i];
        return result;
    }

    /**
     * Invalidate framebuffer attachments that won't be read.
     * On TBDR GPUs, this avoids loading previous tile content from memory.
     *
     * Call this BEFORE clearing or rendering to a framebuffer.
     *
     * @param attachments GL attachment enums to invalidate (e.g., GL_COLOR_ATTACHMENT0)
     */
    public void invalidateFramebufferAttachments(int... attachments) {
        if (!active || !hasInvalidateFramebuffer) return;

        GL43.glInvalidateFramebuffer(GL30.GL_FRAMEBUFFER, attachments);
    }

    /**
     * Hint that tile memory should be flushed efficiently.
     * Call after completing all draws to the current render target.
     */
    public void hintTileFlushComplete() {
        if (!active) return;

        // On Apple GPU, glFlush() signals that pending tile work can be
        // processed. This is a lightweight hint, not a full sync.
        GL11.glFlush();
    }

    /**
     * Get optimal render pass order for TBDR GPUs.
     * Opaque geometry should be rendered first (front-to-back),
     * then cutout geometry (still front-to-back for early-Z benefit
     * on non-discarded fragments), then translucent (back-to-front).
     */
    public RenderPassOrder getOptimalPassOrder() {
        if (active) {
            return RenderPassOrder.TBDR_OPTIMAL;
        }
        return RenderPassOrder.DEFAULT;
    }

    /**
     * Estimate fragment shader savings from front-to-back sorting.
     * Based on typical overdraw factor in Minecraft scenes.
     *
     * @param totalFragments total fragments submitted
     * @param visibleSections number of visible chunk sections
     */
    public void recordFrameStats(long totalFragments, int visibleSections) {
        if (!active) return;

        // Typical overdraw in Minecraft: 1.5-3x
        // Front-to-back sorting eliminates ~40-60% of overdraw fragments
        // Conservative estimate: 30% savings
        long estimated = (long) (totalFragments * 0.3);
        fragmentsSavedEstimate.addAndGet(estimated);
    }

    /**
     * Determine if a full-screen clear should be used instead of scissor clear.
     * On TBDR GPUs, full-screen clear is preferred because it avoids loading
     * previous tile content (the GPU knows the entire tile will be overwritten).
     *
     * @return true if full-screen clear is recommended
     */
    public boolean preferFullScreenClear() {
        return active;
    }

    /**
     * Get the GPU tile size (in pixels) for this platform.
     * Useful for aligning viewport/scissor operations to tile boundaries.
     *
     * @return tile size in pixels (32 for Apple GPU, 0 for non-tiled)
     */
    public int getGpuTileSize() {
        return active ? TILE_SIZE : 0;
    }

    public boolean isActive() { return active; }
    public long getFramesSorted() { return framesSorted.get(); }
    public long getFragmentsSavedEstimate() { return fragmentsSavedEstimate.get(); }

    /**
     * Render pass ordering strategy.
     */
    public enum RenderPassOrder {
        /** Default: solid → cutout → translucent (no specific sorting). */
        DEFAULT,
        /** TBDR optimal: solid(front→back) → cutout(front→back) → translucent(back→front). */
        TBDR_OPTIMAL
    }
}
