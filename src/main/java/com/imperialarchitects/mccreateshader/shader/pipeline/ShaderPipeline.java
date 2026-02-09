package com.imperialarchitects.mccreateshader.shader.pipeline;

import com.imperialarchitects.mccreateshader.config.MccsConfig;
import com.imperialarchitects.mccreateshader.shader.framebuffer.FramebufferManager;
import com.imperialarchitects.mccreateshader.shader.glsl.GlslPatcher;
import com.imperialarchitects.mccreateshader.shader.glsl.GlslPreprocessor;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Main shader pipeline orchestrator.
 * Manages the complete rendering pipeline:
 *
 *   shadow → shadowcomp → prepare → gbuffers_* → deferred → composite → final
 *
 * Loads shader programs from a shader pack directory, handles fallback chains,
 * and coordinates FBO binding between pipeline stages.
 */
public final class ShaderPipeline {

    private static final Logger LOGGER = LogUtils.getLogger();

    private final FramebufferManager framebufferManager;
    private final GlslPreprocessor preprocessor;

    /** Shadow program. */
    private ShadowProgram shadowProgram;

    /** Gbuffers programs keyed by type. */
    private final EnumMap<GbuffersProgram.Type, GbuffersProgram> gbuffersPrograms = new EnumMap<>(GbuffersProgram.Type.class);

    /** Composite passes in execution order. */
    private final List<CompositeProgram> deferredPasses = new ArrayList<>();
    private final List<CompositeProgram> compositePasses = new ArrayList<>();
    private CompositeProgram finalPass;

    /** Pipeline state. */
    private boolean loaded = false;
    private int frameCounter = 0;
    private Path shaderPackPath;

    /** Active gbuffers program (set during rendering). */
    private GbuffersProgram activeGbuffersProgram;

    public ShaderPipeline(FramebufferManager framebufferManager) {
        this.framebufferManager = framebufferManager;
        this.preprocessor = null; // Set during load
    }

    /**
     * Load a shader pack from the given directory.
     *
     * @param packPath path to the shader pack root (containing shaders/ directory)
     * @return true if at least one program was loaded successfully
     */
    public boolean load(Path packPath) {
        unload();
        this.shaderPackPath = packPath;

        Path shadersDir = packPath.resolve("shaders");
        if (!Files.isDirectory(shadersDir)) {
            LOGGER.error("Shader pack missing 'shaders' directory: {}", packPath);
            return false;
        }

        Map<String, String> defines = GlslPreprocessor.createStandardDefines(
                MccsConfig.SHADER.shadowMapResolution.get(),
                MccsConfig.SHADER.enableShadowPass.get());
        GlslPreprocessor preproc = new GlslPreprocessor(shadersDir, defines);

        int loadedCount = 0;

        // Load shadow program
        if (MccsConfig.SHADER.enableShadowPass.get()) {
            shadowProgram = loadShadowProgram(shadersDir, preproc);
            if (shadowProgram != null) loadedCount++;
        }

        // Load gbuffers programs
        for (GbuffersProgram.Type type : GbuffersProgram.Type.values()) {
            GbuffersProgram program = loadGbuffersProgram(type, shadersDir, preproc);
            if (program != null) {
                gbuffersPrograms.put(type, program);
                loadedCount++;
            }
        }

        // Resolve fallbacks for missing gbuffers programs
        resolveGbuffersFallbacks();

        // Load deferred passes
        for (CompositeProgram.Stage stage : CompositeProgram.Stage.values()) {
            if (stage.getFileName().startsWith("deferred")) {
                CompositeProgram pass = loadCompositeProgram(stage, shadersDir, preproc);
                if (pass != null) {
                    deferredPasses.add(pass);
                    loadedCount++;
                }
            }
        }

        // Load composite passes
        for (CompositeProgram.Stage stage : CompositeProgram.Stage.values()) {
            if (stage.getFileName().startsWith("composite")) {
                CompositeProgram pass = loadCompositeProgram(stage, shadersDir, preproc);
                if (pass != null) {
                    compositePasses.add(pass);
                    loadedCount++;
                }
            }
        }

        // Load final pass
        finalPass = loadCompositeProgram(CompositeProgram.Stage.FINAL, shadersDir, preproc);
        if (finalPass != null) loadedCount++;

        loaded = loadedCount > 0;
        LOGGER.info("Shader pipeline loaded: {} programs from {}",
                loadedCount, packPath.getFileName());

        return loaded;
    }

    /**
     * Unload all shader programs and free resources.
     */
    public void unload() {
        if (shadowProgram != null) { shadowProgram.dispose(); shadowProgram = null; }

        for (GbuffersProgram p : gbuffersPrograms.values()) p.dispose();
        gbuffersPrograms.clear();

        for (CompositeProgram p : deferredPasses) p.dispose();
        deferredPasses.clear();

        for (CompositeProgram p : compositePasses) p.dispose();
        compositePasses.clear();

        if (finalPass != null) { finalPass.dispose(); finalPass = null; }

        CompositeProgram.disposeQuad();

        loaded = false;
        frameCounter = 0;
        activeGbuffersProgram = null;
    }

    /**
     * Begin a new frame. Call before any rendering.
     */
    public void beginFrame() {
        if (!loaded) return;
        frameCounter++;
    }

    /**
     * Execute the shadow pass.
     */
    public void beginShadowPass() {
        if (!loaded || shadowProgram == null) return;
        framebufferManager.bindShadowFbo();
        framebufferManager.clearShadowFbo();
        shadowProgram.bind();
        shadowProgram.bindSamplerUnits();
    }

    public void endShadowPass() {
        if (shadowProgram != null) shadowProgram.unbind();
    }

    /**
     * Bind the appropriate gbuffers program for the given render type.
     */
    public void bindGbuffersProgram(GbuffersProgram.Type type) {
        if (!loaded) return;

        GbuffersProgram program = gbuffersPrograms.get(type);
        if (program != null && program.isCompiled()) {
            if (activeGbuffersProgram != program) {
                if (activeGbuffersProgram != null) activeGbuffersProgram.unbind();
                program.bind();
                program.bindSamplerUnits();
                activeGbuffersProgram = program;
            }
        }
    }

    /**
     * Begin gbuffers rendering phase.
     */
    public void beginGbuffersPhase() {
        if (!loaded) return;
        framebufferManager.bindSceneFbo();
        framebufferManager.clearSceneFbo();
        framebufferManager.setDrawBuffers(4);
    }

    /**
     * End gbuffers rendering phase.
     */
    public void endGbuffersPhase() {
        if (activeGbuffersProgram != null) {
            activeGbuffersProgram.unbind();
            activeGbuffersProgram = null;
        }
    }

    /**
     * Execute deferred passes.
     */
    public void executeDeferredPasses(float viewWidth, float viewHeight) {
        if (!loaded || deferredPasses.isEmpty()) return;

        boolean pingPong = false;
        for (CompositeProgram pass : deferredPasses) {
            framebufferManager.bindCompositeFbo(pingPong);
            bindSceneTextures(pass);
            pass.setFrameUniforms(viewWidth, viewHeight, frameCounter, 0, 0, 0, 0);
            pass.renderFullScreenQuad();
            pingPong = !pingPong;
        }
    }

    /**
     * Execute composite passes.
     */
    public void executeCompositePasses(float viewWidth, float viewHeight) {
        if (!loaded || compositePasses.isEmpty()) return;

        boolean pingPong = false;
        for (CompositeProgram pass : compositePasses) {
            framebufferManager.bindCompositeFbo(pingPong);
            bindSceneTextures(pass);
            pass.setFrameUniforms(viewWidth, viewHeight, frameCounter, 0, 0, 0, 0);
            pass.renderFullScreenQuad();
            pingPong = !pingPong;
        }
    }

    /**
     * Execute the final pass (output to screen).
     */
    public void executeFinalPass(float viewWidth, float viewHeight) {
        if (!loaded || finalPass == null) return;

        framebufferManager.bindDefaultFbo();
        bindSceneTextures(finalPass);
        finalPass.setFrameUniforms(viewWidth, viewHeight, frameCounter, 0, 0, 0, 0);
        finalPass.renderFullScreenQuad();
    }

    /**
     * End the frame.
     */
    public void endFrame() {
        framebufferManager.bindDefaultFbo();
    }

    // ===== Loading helpers =====

    private ShadowProgram loadShadowProgram(Path shadersDir, GlslPreprocessor preproc) {
        String vertSrc = loadShaderSource(shadersDir, "shadow.vsh", preproc);
        String fragSrc = loadShaderSource(shadersDir, "shadow.fsh", preproc);
        if (vertSrc == null || fragSrc == null) return null;

        ShadowProgram program = new ShadowProgram(MccsConfig.SHADER.shadowMapResolution.get());
        if (program.compile(vertSrc, fragSrc)) return program;
        return null;
    }

    private GbuffersProgram loadGbuffersProgram(GbuffersProgram.Type type, Path shadersDir, GlslPreprocessor preproc) {
        String vertSrc = loadShaderSource(shadersDir, type.getFileName() + ".vsh", preproc);
        String fragSrc = loadShaderSource(shadersDir, type.getFileName() + ".fsh", preproc);
        if (vertSrc == null || fragSrc == null) return null;

        // Skip compute shaders
        if (GlslPatcher.isComputeShader(vertSrc) || GlslPatcher.isComputeShader(fragSrc)) {
            LOGGER.warn("Skipping compute shader: {} (GL 4.1 limitation)", type.getFileName());
            return null;
        }

        GbuffersProgram program = new GbuffersProgram(type, false);
        if (program.compile(vertSrc, fragSrc)) return program;
        return null;
    }

    private CompositeProgram loadCompositeProgram(CompositeProgram.Stage stage, Path shadersDir, GlslPreprocessor preproc) {
        String vertSrc = loadShaderSource(shadersDir, stage.getFileName() + ".vsh", preproc);
        String fragSrc = loadShaderSource(shadersDir, stage.getFileName() + ".fsh", preproc);
        if (vertSrc == null || fragSrc == null) return null;

        if (GlslPatcher.isComputeShader(vertSrc) || GlslPatcher.isComputeShader(fragSrc)) {
            LOGGER.warn("Skipping compute shader stage: {} (GL 4.1 limitation)", stage.getFileName());
            return null;
        }

        CompositeProgram program = new CompositeProgram(stage);
        if (program.compile(vertSrc, fragSrc)) return program;
        return null;
    }

    private String loadShaderSource(Path shadersDir, String fileName, GlslPreprocessor preproc) {
        Path file = shadersDir.resolve(fileName);
        if (!Files.exists(file)) return null;

        try {
            String source = Files.readString(file);
            return preproc.process(source, fileName);
        } catch (IOException e) {
            LOGGER.error("Failed to load shader source: {}", fileName, e);
            return null;
        }
    }

    private void resolveGbuffersFallbacks() {
        for (GbuffersProgram.Type type : GbuffersProgram.Type.values()) {
            if (gbuffersPrograms.containsKey(type)) continue;

            // Walk fallback chain
            GbuffersProgram.Type fallback = type.getFallback();
            while (fallback != null) {
                if (gbuffersPrograms.containsKey(fallback)) {
                    gbuffersPrograms.put(type, gbuffersPrograms.get(fallback));
                    LOGGER.debug("Gbuffers fallback: {} → {}", type.getFileName(), fallback.getFileName());
                    break;
                }
                fallback = fallback.getFallback();
            }
        }
    }

    private void bindSceneTextures(ShaderPass pass) {
        for (int i = 0; i < 4; i++) {
            framebufferManager.bindColorTexture(i, 4 + i);
        }
        for (int i = 0; i < 3; i++) {
            framebufferManager.bindDepthTexture(i, 20 + i);
        }
        framebufferManager.bindShadowTexture(0, 23);
        framebufferManager.bindShadowTexture(1, 24);
        framebufferManager.bindShadowColor(0, 25);
        framebufferManager.bindShadowColor(1, 26);
    }

    // Getters
    public boolean isLoaded() { return loaded; }
    public int getFrameCounter() { return frameCounter; }
    public ShadowProgram getShadowProgram() { return shadowProgram; }
    public GbuffersProgram getGbuffersProgram(GbuffersProgram.Type type) { return gbuffersPrograms.get(type); }
    public int getLoadedProgramCount() {
        return gbuffersPrograms.size() + deferredPasses.size() + compositePasses.size()
                + (shadowProgram != null ? 1 : 0) + (finalPass != null ? 1 : 0);
    }
    public FramebufferManager getFramebufferManager() { return framebufferManager; }
    public Path getShaderPackPath() { return shaderPackPath; }
}
