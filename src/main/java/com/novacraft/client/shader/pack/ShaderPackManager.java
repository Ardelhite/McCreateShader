package com.novacraft.client.shader.pack;

import com.novacraft.forge.ForgeConfigBridge;
import com.novacraft.client.shader.framebuffer.FramebufferManager;
import com.novacraft.client.shader.pipeline.ShaderPipeline;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import org.slf4j.Logger;

import java.io.IOException;
import java.net.URI;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Stream;

/**
 * Manages shader pack detection, loading, and lifecycle.
 * Scans the shaderpacks/ directory for available shader packs
 * and coordinates loading/unloading with the ShaderPipeline.
 *
 * Shader pack directory structure:
 *   .minecraft/
 *     shaderpacks/
 *       PackName/
 *         shaders/
 *           shadow.vsh, shadow.fsh
 *           gbuffers_terrain.vsh, gbuffers_terrain.fsh
 *           composite.vsh, composite.fsh
 *           final.vsh, final.fsh
 *           ...
 *       PackName.zip  (zip packs also supported in future)
 */
public final class ShaderPackManager {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String SHADERPACKS_DIR = "shaderpacks";

    private static final ShaderPackManager INSTANCE = new ShaderPackManager();

    private final FramebufferManager framebufferManager = new FramebufferManager();
    private ShaderPipeline activePipeline;
    private String activePackName = "";
    private List<String> availablePacks = Collections.emptyList();
    private boolean initialized = false;
    private FileSystem zipFileSystem;

    /** Pending actions — deferred to the start of the next frame to avoid mid-frame FBO invalidation. */
    private volatile String pendingLoadPack = null;
    private volatile boolean pendingUnload = false;

    private ShaderPackManager() {}

    public static ShaderPackManager getInstance() {
        return INSTANCE;
    }

    /**
     * Request a shader pack load at the start of the next frame.
     * Safe to call from GUI event handlers.
     */
    public void requestLoadShaderPack(String packName) {
        pendingUnload = false;
        pendingLoadPack = packName;
    }

    /**
     * Request shader unload at the start of the next frame.
     * Safe to call from GUI event handlers.
     */
    public void requestUnloadShaderPack() {
        pendingLoadPack = null;
        pendingUnload = true;
    }

    /**
     * Request shader reload at the start of the next frame.
     */
    public void requestReloadShaderPack() {
        if (!activePackName.isEmpty()) {
            requestLoadShaderPack(activePackName);
        }
    }

    /**
     * Process any pending load/unload actions.
     * Must be called BEFORE the FBO swap in GameRendererMixin (at the start of the frame).
     */
    public void processPendingActions() {
        if (pendingUnload) {
            pendingUnload = false;
            LOGGER.info("Processing pending shader unload");
            unloadShaderPack();
        }
        String pack = pendingLoadPack;
        if (pack != null) {
            pendingLoadPack = null;
            LOGGER.info("Processing pending shader pack load: '{}'", pack);
            long start = System.nanoTime();
            loadShaderPack(pack);
            long elapsed = (System.nanoTime() - start) / 1_000_000;
            LOGGER.info("Shader pack load completed in {}ms", elapsed);
        }
    }

    /**
     * Initialize the shader pack manager.
     * Scans for available packs and loads the configured pack.
     */
    public void initialize() {
        if (initialized) return;
        initialized = true;

        scanShaderPacks();

        if (ForgeConfigBridge.SHADER.enableShaders.get()) {
            String packName = ForgeConfigBridge.SHADER.shaderPackName.get();
            if (!packName.isEmpty()) {
                loadShaderPack(packName);
            }
        }

        LOGGER.info("ShaderPackManager initialized: {} packs found, active='{}'",
                availablePacks.size(), activePackName);
    }

    /**
     * Scan the shaderpacks directory for available shader packs.
     */
    public void scanShaderPacks() {
        Path shaderpacksDir = getShaderpacksDir();
        List<String> packs = new ArrayList<>();

        if (!Files.isDirectory(shaderpacksDir)) {
            try {
                Files.createDirectories(shaderpacksDir);
                LOGGER.info("Created shaderpacks directory: {}", shaderpacksDir);
            } catch (IOException e) {
                LOGGER.error("Failed to create shaderpacks directory", e);
            }
            availablePacks = packs;
            return;
        }

        try (Stream<Path> stream = Files.list(shaderpacksDir)) {
            stream.forEach(path -> {
                if (Files.isDirectory(path)) {
                    // Check for shaders/ subdirectory
                    if (Files.isDirectory(path.resolve("shaders"))) {
                        packs.add(path.getFileName().toString());
                    }
                } else if (path.toString().endsWith(".zip")) {
                    // Zip packs (future support)
                    packs.add(path.getFileName().toString());
                }
            });
        } catch (IOException e) {
            LOGGER.error("Failed to scan shaderpacks directory", e);
        }

        Collections.sort(packs);
        availablePacks = Collections.unmodifiableList(packs);
        LOGGER.debug("Found {} shader packs: {}", packs.size(), packs);
    }

    /**
     * Load a shader pack by name.
     * Supports both directory-based packs and .zip packs.
     *
     * @param packName the pack directory or zip file name
     * @return true if the pack was loaded successfully
     */
    public boolean loadShaderPack(String packName) {
        long t0 = System.nanoTime();
        unloadShaderPack();

        if (packName == null || packName.isEmpty()) {
            LOGGER.info("No shader pack specified");
            return false;
        }

        Path packPath = getShaderpacksDir().resolve(packName);
        Path rootPath;

        if (packName.endsWith(".zip") && Files.isRegularFile(packPath)) {
            // Open zip file as a FileSystem
            try {
                zipFileSystem = FileSystems.newFileSystem(packPath, (ClassLoader) null);
                rootPath = zipFileSystem.getPath("/");
            } catch (IOException e) {
                LOGGER.error("Failed to open shader pack zip: {}", packName, e);
                return false;
            }
        } else if (Files.isDirectory(packPath)) {
            rootPath = packPath;
        } else {
            LOGGER.error("Shader pack not found: {}", packName);
            return false;
        }

        long t1 = System.nanoTime();
        LOGGER.info("Shader load phase 1 (unload+open): {}ms", (t1 - t0) / 1_000_000);

        // Initialize framebuffers
        Minecraft mc = Minecraft.getInstance();
        int width = mc.getWindow().getWidth();
        int height = mc.getWindow().getHeight();
        int shadowRes = ForgeConfigBridge.SHADER.shadowMapResolution.get();
        LOGGER.info("Creating framebuffers: {}x{}, shadow={}", width, height, shadowRes);
        framebufferManager.initialize(width, height, shadowRes);

        long t2 = System.nanoTime();
        LOGGER.info("Shader load phase 2 (framebuffers): {}ms", (t2 - t1) / 1_000_000);

        // Load the pipeline
        activePipeline = new ShaderPipeline(framebufferManager);
        if (!activePipeline.load(rootPath)) {
            LOGGER.error("Failed to load shader pack: {}", packName);
            unloadShaderPack();
            return false;
        }

        long t3 = System.nanoTime();
        LOGGER.info("Shader load phase 3 (pipeline compile): {}ms", (t3 - t2) / 1_000_000);

        activePackName = packName;

        // Persist the chosen pack name to config
        ForgeConfigBridge.SHADER.shaderPackName.set(packName);
        if (ForgeConfigBridge.CLIENT_SPEC.isLoaded()) {
            ForgeConfigBridge.CLIENT_SPEC.save();
        }

        LOGGER.info("Shader pack loaded: '{}' ({} programs)", packName, activePipeline.getLoadedProgramCount());
        return true;
    }

    /**
     * Unload the current shader pack.
     */
    public void unloadShaderPack() {
        if (activePipeline != null) {
            activePipeline.unload();
            activePipeline = null;
        }
        framebufferManager.dispose();

        // Close zip file system if open
        if (zipFileSystem != null) {
            try {
                zipFileSystem.close();
            } catch (IOException e) {
                LOGGER.warn("Failed to close zip file system", e);
            }
            zipFileSystem = null;
        }

        activePackName = "";
    }

    /**
     * Reload the current shader pack (e.g., after editing shader files).
     */
    public void reloadShaderPack() {
        if (activePackName.isEmpty()) return;
        LOGGER.info("Reloading shader pack: '{}'", activePackName);
        String name = activePackName;
        loadShaderPack(name);
    }

    /**
     * Handle window resize.
     */
    public void onResize(int width, int height) {
        if (framebufferManager.isInitialized()) {
            framebufferManager.resize(width, height);
        }
    }

    /**
     * Check if shaders are currently active.
     */
    public boolean isShadersActive() {
        return activePipeline != null && activePipeline.isLoaded();
    }

    /**
     * Get the shaderpacks directory path.
     */
    private Path getShaderpacksDir() {
        return Minecraft.getInstance().gameDirectory.toPath().resolve(SHADERPACKS_DIR);
    }

    // Getters
    public ShaderPipeline getActivePipeline() { return activePipeline; }
    public FramebufferManager getFramebufferManager() { return framebufferManager; }
    public String getActivePackName() { return activePackName; }
    public List<String> getAvailablePacks() { return availablePacks; }
}
