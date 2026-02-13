package com.novacraft.client.gui;

import com.novacraft.client.platform.TbdrHints;
import com.novacraft.client.platform.UnifiedMemoryAllocator;
import com.novacraft.forge.ForgeConfigBridge;
import com.novacraft.client.render.backend.GLCapabilities;
import com.novacraft.core.util.PlatformDetector;
import com.novacraft.client.texture.ctm.ConnectedTextureManager;
import com.novacraft.client.lod.ClientLodManager;
import com.novacraft.client.render.terrain.ChunkRenderManager;
import com.novacraft.client.render.backend.GlStateManager41;
import com.novacraft.client.shader.pack.ShaderPackManager;
import java.util.ArrayList;
import java.util.List;

/**
 * Generates debug overlay text for the F3 debug screen.
 * Appended to the left side of the vanilla debug overlay.
 *
 * Shows performance statistics for all active NovaCraftMod modules:
 * - Rendering pipeline stats
 * - Shader pack info
 * - LOD chunk counts
 * - Memory savings
 * - Apple Silicon stats
 * - Thread pool utilization
 */
public final class DebugOverlay {

    private static boolean enabled = false;

    private DebugOverlay() {}

    public static void setEnabled(boolean value) { enabled = value; }
    public static boolean isEnabled() { return enabled; }
    public static void toggle() { enabled = !enabled; }

    /**
     * Generate debug overlay lines to append to the F3 screen.
     *
     * @return list of debug text lines
     */
    public static List<String> getDebugLines() {
        List<String> lines = new ArrayList<>();

        lines.add("");
        lines.add("[NovaCraftMod]");

        // Platform
        addPlatformInfo(lines);

        // Rendering
        addRenderingInfo(lines);

        // Shaders
        addShaderInfo(lines);

        // LOD
        addLodInfo(lines);

        // CTM
        addCtmInfo(lines);

        // Threading
        addThreadingInfo(lines);

        // Apple Silicon
        if (PlatformDetector.isAppleSilicon()) {
            addAppleSiliconInfo(lines);
        }

        return lines;
    }

    private static void addPlatformInfo(List<String> lines) {
        StringBuilder sb = new StringBuilder("Platform: ");
        sb.append(PlatformDetector.getOS());
        sb.append("/").append(PlatformDetector.getArch());

        if (GLCapabilities.isDetected()) {
            sb.append(" GL ").append(GLCapabilities.getMajorVersion())
              .append(".").append(GLCapabilities.getMinorVersion());
        }

        lines.add(sb.toString());
    }

    private static void addRenderingInfo(List<String> lines) {
        if (!ForgeConfigBridge.RENDERING.enableChunkOptimization.get()) return;

        ChunkRenderManager mgr = ChunkRenderManager.getInstance();
        lines.add(String.format("Render: %d/%d sections, %d regions",
                mgr.getVisibleSections(), mgr.getTotalSections(), mgr.getTotalRegions()));
        lines.add(String.format("  Draws: %d (saved %d), Verts: %dK",
                mgr.getDrawCalls(), mgr.getDrawCallsSaved(),
                mgr.getVerticesRendered() / 1000));

        long stateChanges = GlStateManager41.getAndResetStateChanges();
        long redundant = GlStateManager41.getAndResetRedundantChanges();
        if (stateChanges + redundant > 0) {
            lines.add(String.format("  GL State: %d changes (%d redundant avoided)",
                    stateChanges, redundant));
        }
    }

    private static void addShaderInfo(List<String> lines) {
        ShaderPackManager spm = ShaderPackManager.getInstance();
        if (spm.isShadersActive()) {
            lines.add("Shader: " + spm.getActivePackName());
        }
    }

    private static void addLodInfo(List<String> lines) {
        if (!ForgeConfigBridge.LOD.enableLod.get()) return;

        ClientLodManager lod = ClientLodManager.getInstance();
        if (lod.isInitialized()) {
            lines.add(String.format("LOD: %d chunks loaded (%s)",
                    lod.getLoadedChunkCount(), lod.getCurrentDimension()));

            var renderer = lod.getRenderer();
            if (renderer.isInitialized()) {
                lines.add(String.format("  Rendered: %d chunks, %d quads",
                        renderer.getChunksRendered(), renderer.getQuadsRendered()));
            }
        }
    }

    private static void addCtmInfo(List<String> lines) {
        if (!ForgeConfigBridge.CTM.enableCtm.get()) return;

        ConnectedTextureManager ctm = ConnectedTextureManager.getInstance();
        if (ctm.isLoaded()) {
            lines.add("CTM: " + ctm.getDefinitionCount() + " definitions");
        }
    }

    private static void addThreadingInfo(List<String> lines) {
        int pCores = PlatformDetector.getPerformanceCores();
        int eCores = PlatformDetector.getEfficiencyCores();
        if (pCores > 0 || eCores > 0) {
            lines.add(String.format("Cores: P=%d E=%d (total %d)",
                    pCores, eCores, Runtime.getRuntime().availableProcessors()));
        }
    }

    private static void addAppleSiliconInfo(List<String> lines) {
        TbdrHints tbdr = TbdrHints.getInstance();
        if (tbdr.isActive()) {
            lines.add(String.format("TBDR: %d frames sorted",
                    tbdr.getFramesSorted()));
        }

        UnifiedMemoryAllocator uma = UnifiedMemoryAllocator.getInstance();
        if (uma.isActive()) {
            lines.add(String.format("UMA: %dMB uploaded, %dMB mapped",
                    uma.getBytesUploaded() / (1024 * 1024),
                    uma.getBytesMapped() / (1024 * 1024)));
        }
    }
}
