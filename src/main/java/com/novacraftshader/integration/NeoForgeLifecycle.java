package com.novacraftshader.integration;

import com.mojang.logging.LogUtils;
import com.novacraftshader.NovaCraftShader;
import com.novacraftshader.api.NovaCraftShaderCompute;
import com.novacraftshader.core.VulkanContext;
import com.novacraftshader.core.VulkanProbe;
import com.novacraftshader.diagnostics.ArtifactRun;
import com.novacraftshader.diagnostics.CapabilityReport;
import com.novacraftshader.diagnostics.CapabilityReporter;
import com.novacraftshader.diagnostics.ValidationMessageCollector;
import com.novacraftshader.integration.sodium.SodiumIntegration;
import com.novacraftshader.testing.TestControllerServer;
import net.minecraft.SharedConstants;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.ModList;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.fml.loading.FMLPaths;
import org.slf4j.Logger;

import java.nio.file.Path;

/**
 * Ties the mod into NeoForge's client startup.
 *
 * <p>Only the client side exists, so there is no server hook to write. The
 * probe runs once during client setup and writes its report next to the game
 * directory, where a user can find it and CI can collect it. The TestController
 * starts afterwards, so its first {@code dump-capabilities} already has
 * something to return.
 */
public final class NeoForgeLifecycle {

    private static final Logger LOGGER = LogUtils.getLogger();

    private final ModContainer container;

    private volatile ArtifactRun run;
    private volatile VulkanContext vulkan;
    private volatile CapabilityReport report;
    private volatile ValidationMessageCollector validation;
    private volatile TestControllerServer testController;
    private volatile VulkanBridge bridge;
    private volatile MetalLayerBridge metalBridge;

    public NeoForgeLifecycle(ModContainer container) {
        this.container = container;
    }

    /** The most recent capability report, or null before client setup runs. */
    public CapabilityReport report() {
        return report;
    }

    /** Where the mod writes its diagnostics. */
    public static Path artifactDirectory() {
        return FMLPaths.GAMEDIR.get().resolve(NovaCraftShader.MOD_ID);
    }

    /**
     * Probe Vulkan, write the capability report, and open the control socket.
     *
     * <p>Runs through {@code enqueueWork} because client setup is dispatched in
     * parallel across mods, and Vulkan loading is process-wide state.
     */
    public void onClientSetup(FMLClientSetupEvent event) {
        event.enqueueWork(this::startUp);
    }

    private void startUp() {
        run = ArtifactRun.begin(artifactDirectory());

        VulkanProbe.ProbeResult result = VulkanProbe.run(
                run.logs().resolve("validation.jsonl"),
                container.getModInfo().getVersion().toString(),
                minecraftVersion(),
                neoForgeVersion());

        vulkan = result.context();
        // At the root rather than inside the run directory: the point of the
        // cache is to survive launches, and each launch gets a new run id.
        vulkan.setPipelineCachePath(run.root().resolve("pipeline-cache.bin"));
        // Other mods reach Vulkan only through the public API.
        NovaCraftShaderCompute.install(vulkan);
        report = result.report();
        validation = result.validation();

        CapabilityReporter.logSummary(report);
        CapabilityReporter.write(report, run.directory());
        run.writeManifest(report, validation);

        // The instance stays open for the session, so it has to be released on
        // the way out. Minecraft offers no client shutdown event that is
        // guaranteed to run, so this hangs off the JVM instead.
        Runtime.getRuntime().addShutdownHook(
                new Thread(this::shutDown, "novacraftshader-shutdown"));

        // The handshake goes at the root, not inside the run directory: a
        // client has to find it without knowing the run id first.
        // The bridge is what puts Vulkan output on screen at all, since
        // Minecraft's window belongs to OpenGL.
        bridge = new VulkanBridge(vulkan);
        bridge.register(net.neoforged.neoforge.common.NeoForge.EVENT_BUS);
        // The successor to the CPU bridge above: same job, no host-memory copy.
        metalBridge = new MetalLayerBridge(vulkan);
        metalBridge.register(net.neoforged.neoforge.common.NeoForge.EVENT_BUS);

        // In Vulkan-window mode the game window has no GL context at all, and
        // the presenter is its only source of pixels. Hooked in here because
        // this is the first moment the Vulkan context exists; the flip seam
        // has been skipping frames until now.
        if (VulkanWindowMode.isActive()) {
            // The mirror first: chunk meshes start flowing the moment a world
            // loads, and any mesh uploaded before installation is simply never
            // mirrored until its section rebuilds.
            if ("metal".equals(com.novacraftshader.DevMode.windowBackend())) {
                // The native bridge's pass replay (B3): sky, Sodium terrain
                // and the immediate passes. Only the vanilla-terrain mirror
                // still waits for its Metal replay.
                SodiumTerrainMirror.installMetal();
                ImmediateMirror.installMetal();
                VulkanWindowMode.setMetalPresenter(new MetalPresenter());
            } else {
                TerrainMirror.install(vulkan);
                ImmediateMirror.install(vulkan);
                SodiumTerrainMirror.install(vulkan);
                VulkanWindowMode.setPresenter(new WindowVulkanPresenter(vulkan));
            }
        }

        // Looked at once at startup so a launch log records it, and looked at
        // again on demand by dump-sodium. Nothing is patched either way: plan
        // section 9.1 asks that this mod's presence alone not change how Sodium
        // draws, and at this phase it does not change it at all.
        SodiumIntegration.logSummary(SodiumIntegration.survey());

        testController = TestControllerServer.start(
                run, () -> report, () -> validation, () -> vulkan, () -> bridge,
                () -> metalBridge);
    }

    private void shutDown() {
        NovaCraftShaderCompute.uninstall();
        VulkanBridge current = bridge;
        bridge = null;
        if (current != null) {
            current.disable();
        }
        MetalLayerBridge metal = metalBridge;
        metalBridge = null;
        if (metal != null) {
            metal.disable();
        }
        WindowVulkanPresenter presenter = VulkanWindowMode.presenter();
        VulkanWindowMode.setPresenter(null);
        if (presenter != null) {
            presenter.close();
        }
        MetalPresenter nativePresenter = VulkanWindowMode.metalPresenter();
        VulkanWindowMode.setMetalPresenter(null);
        if (nativePresenter != null) {
            nativePresenter.close();
        }
        if (TerrainMirror.isInstalled()) {
            // After the presenter's device wait, so nothing still reads the
            // mirrored buffers.
            TerrainMirror.uninstall();
        }
        if (ImmediateMirror.isInstalled()) {
            ImmediateMirror.uninstall();
        }
        if (SodiumTerrainMirror.isInstalled()) {
            SodiumTerrainMirror.uninstall();
        }
        com.novacraftshader.metal.MetalBridge.close();
        VulkanContext context = vulkan;
        vulkan = null;
        if (context != null) {
            context.close();
        }
    }

    private static String minecraftVersion() {
        try {
            return SharedConstants.getCurrentVersion().getName();
        } catch (Throwable t) {
            LOGGER.debug("Minecraft version unavailable: {}", t.toString());
            return "unknown";
        }
    }

    private static String neoForgeVersion() {
        return ModList.get()
                .getModContainerById("neoforge")
                .map(mod -> mod.getModInfo().getVersion().toString())
                .orElse("unknown");
    }
}
