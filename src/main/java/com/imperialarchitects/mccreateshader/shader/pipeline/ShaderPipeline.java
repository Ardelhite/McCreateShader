package com.imperialarchitects.mccreateshader.shader.pipeline;

import com.imperialarchitects.mccreateshader.config.MccsConfig;
import com.imperialarchitects.mccreateshader.shader.framebuffer.FramebufferManager;
import com.imperialarchitects.mccreateshader.shader.glsl.GlslPatcher;
import com.imperialarchitects.mccreateshader.shader.glsl.GlslPreprocessor;
import com.mojang.logging.LogUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;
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

    /** Built-in passthrough final shader (used when composite/deferred are unavailable). */
    private CompositeProgram passthroughFinal;

    /** Identity matrix for composite pass uniforms. */
    private static final float[] IDENTITY_MATRIX = {
            1, 0, 0, 0,  0, 1, 0, 0,  0, 0, 1, 0,  0, 0, 0, 1
    };

    /** Pipeline state. */
    private boolean loaded = false;
    private int frameCounter = 0;
    private boolean frameActive = false;
    private int savedMainFboId = -1;
    private Path shaderPackPath;

    /** Captured frame data from renderLevel(). */
    private final float[] capturedModelView = new float[16];
    private final float[] capturedProjection = new float[16];
    private final float[] capturedMVP = new float[16];
    private float capturedCameraX, capturedCameraY, capturedCameraZ;
    private float capturedSunX, capturedSunY, capturedSunZ;
    private long capturedWorldTime;
    private float capturedRainStrength;
    private float capturedWetness;
    private float capturedFrameTime;
    private long lastFrameNanos;
    private boolean hasFrameData = false;

    /** Level render phase flag (true during renderLevel, false during GUI). */
    private boolean inLevelRender = false;

    /** Shadow pass state. */
    private boolean shadowPassActive = false;
    private final float[] shadowModelViewMatrix = new float[16];
    private final float[] shadowProjectionMatrix = new float[16];
    private boolean hasShadowData = false;

    /** Composite ping-pong state (reset each frame). */
    private boolean compositePingPong = false;
    private boolean hasCompositeOutput = false;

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

        // Always create built-in passthrough final shader for diagnostic/fallback use
        passthroughFinal = createPassthroughFinalPass();
        if (passthroughFinal != null) {
            LOGGER.info("Built-in passthrough final shader compiled successfully");
        } else {
            LOGGER.error("Failed to compile built-in passthrough final shader!");
        }

        loaded = loadedCount > 0 || passthroughFinal != null;
        LOGGER.info("Shader pipeline loaded: {} programs from {} (passthrough={})",
                loadedCount, packPath.getFileName(), passthroughFinal != null);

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
        if (passthroughFinal != null) { passthroughFinal.dispose(); passthroughFinal = null; }

        CompositeProgram.disposeQuad();

        loaded = false;
        frameCounter = 0;
        shadowPassActive = false;
        hasShadowData = false;
        activeGbuffersProgram = null;
    }

    /**
     * Begin a new frame. Call before any rendering.
     */
    public void beginFrame() {
        if (!loaded) return;
        frameCounter++;
        frameActive = true;
        shadowPassActive = false;
        compositePingPong = false;
        hasCompositeOutput = false;
    }

    /**
     * Capture frame data from renderLevel().
     * Called at the end of renderLevel() to save matrices and environment data
     * for use in deferred/composite/final passes.
     *
     * @param modelView    gbufferModelView matrix (16 floats, column-major)
     * @param projection   gbufferProjection matrix (16 floats, column-major)
     * @param cameraX      camera world X
     * @param cameraY      camera world Y
     * @param cameraZ      camera world Z
     * @param sunAngle     sun angle in radians (celestial angle * 2pi)
     * @param worldTime    world day time (0-24000)
     * @param rainStrength rain strength (0.0-1.0)
     * @param wetness      wetness accumulation (0.0-1.0)
     */
    public void captureFrameData(float[] modelView, float[] projection,
                                 float cameraX, float cameraY, float cameraZ,
                                 float sunAngle, long worldTime,
                                 float rainStrength, float wetness) {
        System.arraycopy(modelView, 0, capturedModelView, 0, 16);
        System.arraycopy(projection, 0, capturedProjection, 0, 16);

        // Compute MVP = projection * modelView
        multiplyMatrix4(projection, modelView, capturedMVP);

        this.capturedCameraX = cameraX;
        this.capturedCameraY = cameraY;
        this.capturedCameraZ = cameraZ;

        // Compute sun direction in view space
        // Sun position is at angle sunAngle from zenith, in the XZ plane rotated by modelView
        float sunWorldY = (float) Math.cos(sunAngle);
        float sunWorldZ = (float) Math.sin(sunAngle);
        // Transform sun direction by the rotation part of modelView (upper-left 3x3)
        capturedSunX = modelView[0] * 0 + modelView[4] * sunWorldY + modelView[8]  * sunWorldZ;
        capturedSunY = modelView[1] * 0 + modelView[5] * sunWorldY + modelView[9]  * sunWorldZ;
        capturedSunZ = modelView[2] * 0 + modelView[6] * sunWorldY + modelView[10] * sunWorldZ;
        // Normalize
        float len = (float) Math.sqrt(capturedSunX * capturedSunX + capturedSunY * capturedSunY + capturedSunZ * capturedSunZ);
        if (len > 0.001f) {
            capturedSunX /= len;
            capturedSunY /= len;
            capturedSunZ /= len;
        }

        this.capturedWorldTime = worldTime;
        this.capturedRainStrength = rainStrength;
        this.capturedWetness = wetness;

        // Compute frame time
        long now = System.nanoTime();
        if (lastFrameNanos > 0) {
            capturedFrameTime = (now - lastFrameNanos) / 1_000_000_000.0f;
        }
        lastFrameNanos = now;

        hasFrameData = true;
    }

    /**
     * Compute shadow matrices from the celestial angle.
     * Creates a rotation-only shadow model-view (look-at from sun direction)
     * and an orthographic shadow projection covering the shadow distance.
     *
     * @param celestialAngle Minecraft's celestial angle (0 = noon, 0.5 = midnight)
     */
    public void computeShadowMatrices(float celestialAngle) {
        float shadowDist = shadowProgram != null ? shadowProgram.getShadowDistance() : 128.0f;

        // Sun angle in radians
        float sunAngle = celestialAngle * (float) (Math.PI * 2.0);

        // Sun direction in world space (MC: sun moves in Y-Z plane)
        float sunDirX = 0.0f;
        float sunDirY = (float) Math.cos(sunAngle);
        float sunDirZ = (float) Math.sin(sunAngle);

        // Shadow model-view: rotation-only look-at from sun direction toward origin
        computeShadowLookAt(sunDirX, sunDirY, sunDirZ, shadowModelViewMatrix);

        // Shadow projection: orthographic covering shadow distance
        computeOrtho(-shadowDist, shadowDist, -shadowDist, shadowDist,
                -shadowDist * 4.0f, shadowDist * 4.0f, shadowProjectionMatrix);

        hasShadowData = true;
    }

    /**
     * Compute a rotation-only look-at matrix from the given eye direction toward origin.
     * No translation component since rendering is camera-relative.
     */
    private static void computeShadowLookAt(float eyeX, float eyeY, float eyeZ, float[] result) {
        // Forward: from eye toward origin
        float fx = -eyeX, fy = -eyeY, fz = -eyeZ;
        float fLen = (float) Math.sqrt(fx * fx + fy * fy + fz * fz);
        if (fLen > 0.001f) { fx /= fLen; fy /= fLen; fz /= fLen; }

        // Choose up vector to avoid degeneracy when looking along Y axis
        float upX, upY, upZ;
        if (Math.abs(fy) > 0.9f) {
            upX = 1; upY = 0; upZ = 0;
        } else {
            upX = 0; upY = 1; upZ = 0;
        }

        // Right = forward × up
        float rx = fy * upZ - fz * upY;
        float ry = fz * upX - fx * upZ;
        float rz = fx * upY - fy * upX;
        float rLen = (float) Math.sqrt(rx * rx + ry * ry + rz * rz);
        if (rLen > 0.001f) { rx /= rLen; ry /= rLen; rz /= rLen; }

        // Recompute up = right × forward
        upX = ry * fz - rz * fy;
        upY = rz * fx - rx * fz;
        upZ = rx * fy - ry * fx;

        // Column-major OpenGL matrix (rotation only)
        result[0]  = rx;  result[1]  = upX; result[2]  = -fx; result[3]  = 0;
        result[4]  = ry;  result[5]  = upY; result[6]  = -fy; result[7]  = 0;
        result[8]  = rz;  result[9]  = upZ; result[10] = -fz; result[11] = 0;
        result[12] = 0;   result[13] = 0;   result[14] = 0;   result[15] = 1;
    }

    /**
     * Compute an orthographic projection matrix (column-major).
     */
    private static void computeOrtho(float left, float right, float bottom, float top,
                                      float near, float far, float[] result) {
        Arrays.fill(result, 0.0f);
        result[0]  = 2.0f / (right - left);
        result[5]  = 2.0f / (top - bottom);
        result[10] = -2.0f / (far - near);
        result[12] = -(right + left) / (right - left);
        result[13] = -(top + bottom) / (top - bottom);
        result[14] = -(far + near) / (far - near);
        result[15] = 1.0f;
    }

    /**
     * Multiply two 4x4 matrices (column-major): result = a * b.
     */
    private static void multiplyMatrix4(float[] a, float[] b, float[] result) {
        for (int col = 0; col < 4; col++) {
            for (int row = 0; row < 4; row++) {
                result[col * 4 + row] =
                        a[0 * 4 + row] * b[col * 4 + 0] +
                        a[1 * 4 + row] * b[col * 4 + 1] +
                        a[2 * 4 + row] * b[col * 4 + 2] +
                        a[3 * 4 + row] * b[col * 4 + 3];
            }
        }
    }

    /**
     * Apply captured frame data uniforms to a shader program.
     * Used by MccsShaderBridge to set uniforms on gbuffers programs during MC rendering.
     */
    public void applyFrameDataToProgram(ShaderPass program) {
        if (hasFrameData) {
            program.setCameraPosition(capturedCameraX, capturedCameraY, capturedCameraZ);
            program.setSunMoonPosition(capturedSunX, capturedSunY, capturedSunZ,
                    -capturedSunX, -capturedSunY, -capturedSunZ);
            program.setFrameUniforms(
                    framebufferManager.getSceneWidth(),
                    framebufferManager.getSceneHeight(),
                    frameCounter, capturedFrameTime,
                    capturedWorldTime, capturedRainStrength, capturedWetness);
        }
        if (hasShadowData) {
            program.setShadowMatrices(shadowModelViewMatrix, shadowProjectionMatrix);
        }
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
        executePassList(deferredPasses, viewWidth, viewHeight);
    }

    /**
     * Execute composite passes.
     */
    public void executeCompositePasses(float viewWidth, float viewHeight) {
        if (!loaded || compositePasses.isEmpty()) return;
        executePassList(compositePasses, viewWidth, viewHeight);
    }

    /**
     * Execute a list of composite/deferred passes with proper ping-pong.
     */
    private void executePassList(List<CompositeProgram> passes, float viewWidth, float viewHeight) {
        // Reset GL state that Minecraft may have left in unexpected states
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glDisable(GL11.GL_SCISSOR_TEST);
        GL11.glDisable(GL11.GL_STENCIL_TEST);
        GL11.glDisable(GL30.GL_RASTERIZER_DISCARD);
        GL11.glColorMask(true, true, true, true);
        GL11.glDepthMask(false);

        for (CompositeProgram pass : passes) {
            framebufferManager.bindCompositeFbo(compositePingPong);
            framebufferManager.setDrawBuffers(1);

            // Bind program first so uniforms can be set
            pass.bind();
            pass.bindSamplerUnits();

            // Bind scene textures as inputs (colortex0-3, depth, shadow)
            bindSceneTextures(pass);

            // Override colortex0 with previous composite output if available
            if (hasCompositeOutput) {
                framebufferManager.bindCompositeTexture(!compositePingPong, 4);
            }

            // Set matrices and frame uniforms from captured data
            if (hasFrameData) {
                pass.setMatrices(capturedModelView, capturedProjection, capturedMVP);
                pass.setCameraPosition(capturedCameraX, capturedCameraY, capturedCameraZ);
                pass.setSunMoonPosition(capturedSunX, capturedSunY, capturedSunZ,
                        -capturedSunX, -capturedSunY, -capturedSunZ);
                pass.setFrameUniforms(viewWidth, viewHeight, frameCounter,
                        capturedFrameTime, capturedWorldTime, capturedRainStrength, capturedWetness);
            } else {
                pass.setMatrices(IDENTITY_MATRIX, IDENTITY_MATRIX, IDENTITY_MATRIX);
                pass.setFrameUniforms(viewWidth, viewHeight, frameCounter, 0, 0, 0, 0);
            }
            if (hasShadowData) {
                pass.setShadowMatrices(shadowModelViewMatrix, shadowProjectionMatrix);
            }
            pass.setTextureMatrix(0, IDENTITY_MATRIX);

            pass.renderFullScreenQuad();

            compositePingPong = !compositePingPong;
            hasCompositeOutput = true;
        }

        // Restore depth test for Minecraft
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glDepthMask(true);
    }

    /**
     * Execute the final pass, writing output to the specified framebuffer.
     *
     * @param targetFbo GL framebuffer ID to write to (e.g., Minecraft's mainRenderTarget)
     */
    public void executeFinalPass(float viewWidth, float viewHeight, int targetFbo) {
        if (!loaded || finalPass == null) return;

        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, targetFbo);
        GL11.glViewport(0, 0, (int) viewWidth, (int) viewHeight);

        // Reset GL state for clean rendering
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glDisable(GL11.GL_SCISSOR_TEST);
        GL11.glDisable(GL11.GL_STENCIL_TEST);
        GL11.glDisable(GL30.GL_RASTERIZER_DISCARD);
        GL11.glColorMask(true, true, true, true);
        GL11.glDepthMask(false);

        // Bind program first so uniforms can be set
        finalPass.bind();
        finalPass.bindSamplerUnits();

        // Bind scene textures as inputs
        bindSceneTextures(finalPass);

        // Override colortex0 with last composite output if available
        if (hasCompositeOutput) {
            framebufferManager.bindCompositeTexture(!compositePingPong, 4);
        }

        // Set matrices and frame uniforms from captured data
        if (hasFrameData) {
            finalPass.setMatrices(capturedModelView, capturedProjection, capturedMVP);
            finalPass.setCameraPosition(capturedCameraX, capturedCameraY, capturedCameraZ);
            finalPass.setSunMoonPosition(capturedSunX, capturedSunY, capturedSunZ,
                    -capturedSunX, -capturedSunY, -capturedSunZ);
            finalPass.setFrameUniforms(viewWidth, viewHeight, frameCounter,
                    capturedFrameTime, capturedWorldTime, capturedRainStrength, capturedWetness);
        } else {
            finalPass.setMatrices(IDENTITY_MATRIX, IDENTITY_MATRIX, IDENTITY_MATRIX);
            finalPass.setFrameUniforms(viewWidth, viewHeight, frameCounter, 0, 0, 0, 0);
        }
        if (hasShadowData) {
            finalPass.setShadowMatrices(shadowModelViewMatrix, shadowProjectionMatrix);
        }
        finalPass.setTextureMatrix(0, IDENTITY_MATRIX);

        finalPass.renderFullScreenQuad();

        // Restore GL state for Minecraft's subsequent rendering
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glDepthMask(true);
    }

    /**
     * End the frame. Target FBO is already bound by executeFinalPass.
     */
    public void endFrame() {
        frameActive = false;
    }

    /**
     * Execute the built-in passthrough final pass.
     * Simply copies colortex0 (blitted mainRenderTarget) to the target framebuffer.
     * Used when composite/deferred passes cannot run (no gbuffer data available).
     */
    public void executePassthroughFinal(float viewWidth, float viewHeight, int targetFbo) {
        if (passthroughFinal == null) return;

        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, targetFbo);
        GL11.glViewport(0, 0, (int) viewWidth, (int) viewHeight);

        // Reset GL state that Minecraft may have left in unexpected states
        // after renderLevel(). Without this, the quad may not render correctly.
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glDisable(GL11.GL_SCISSOR_TEST);
        GL11.glDisable(GL11.GL_STENCIL_TEST);
        GL11.glDisable(org.lwjgl.opengl.GL30.GL_RASTERIZER_DISCARD);
        GL11.glColorMask(true, true, true, true);
        GL11.glDepthMask(false);

        passthroughFinal.bind();
        passthroughFinal.bindSamplerUnits();

        // Bind scene colortex0 (contains blitted mainRenderTarget content)
        bindSceneTextures(passthroughFinal);

        passthroughFinal.renderFullScreenQuad();

        // Restore GL state for Minecraft's subsequent rendering (GUI, etc.)
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glDepthMask(true);

        if (frameCounter <= 3) {
            int err = GL11.glGetError();
            LOGGER.info("Passthrough final: frame={}, targetFBO={}, size={}x{}, program={}, " +
                    "colortex0Loc={}, colortexId={}, glError={}",
                    frameCounter, targetFbo, (int) viewWidth, (int) viewHeight,
                    passthroughFinal.getProgramId(),
                    passthroughFinal.uColortex[0],
                    framebufferManager.getColorTexture(0),
                    err == 0 ? "none" : "0x" + Integer.toHexString(err));
        }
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

    /**
     * Create a built-in passthrough final shader.
     * Reads colortex0 and outputs it unchanged — a minimal diagnostic shader.
     */
    private CompositeProgram createPassthroughFinalPass() {
        // These are already GLSL 410, so GlslPatcher will pass them through unchanged
        String vertSrc = "#version 410\n"
                + "in vec4 mccs_Vertex;\n"
                + "in vec4 mccs_MultiTexCoord0;\n"
                + "out vec2 texcoord;\n"
                + "void main() {\n"
                + "    gl_Position = mccs_Vertex;\n"
                + "    texcoord = mccs_MultiTexCoord0.xy;\n"
                + "}\n";

        String fragSrc = "#version 410\n"
                + "uniform sampler2D colortex0;\n"
                + "in vec2 texcoord;\n"
                + "out vec4 fragColor;\n"
                + "void main() {\n"
                + "    fragColor = texture(colortex0, texcoord);\n"
                + "}\n";

        CompositeProgram program = new CompositeProgram(CompositeProgram.Stage.FINAL);
        if (program.compile(vertSrc, fragSrc)) {
            return program;
        }
        LOGGER.error("Passthrough final shader compilation failed");
        return null;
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

    /**
     * Check if any deferred, composite, or final passes are loaded.
     * Used to decide between full pipeline execution and passthrough fallback.
     */
    public boolean hasCompositePipeline() {
        return loaded && (finalPass != null || !compositePasses.isEmpty() || !deferredPasses.isEmpty());
    }

    // Getters
    public int getDeferredPassCount() { return deferredPasses.size(); }
    public int getCompositePassCount() { return compositePasses.size(); }
    public boolean hasFinalPass() { return finalPass != null; }
    public boolean isLoaded() { return loaded; }
    public boolean isFrameActive() { return frameActive; }
    public int getFrameCounter() { return frameCounter; }
    public void setSavedMainFboId(int id) { savedMainFboId = id; }
    public int getSavedMainFboId() { return savedMainFboId; }
    public boolean isInLevelRender() { return inLevelRender; }
    public void setInLevelRender(boolean val) { this.inLevelRender = val; }
    public boolean isShadowPassActive() { return shadowPassActive; }
    public void setShadowPassActive(boolean active) { this.shadowPassActive = active; }
    public boolean hasShadowData() { return hasShadowData; }
    public float[] getShadowModelViewMatrix() { return shadowModelViewMatrix; }
    public float[] getShadowProjectionMatrix() { return shadowProjectionMatrix; }
    public ShadowProgram getShadowProgram() { return shadowProgram; }
    public GbuffersProgram getGbuffersProgram(GbuffersProgram.Type type) { return gbuffersPrograms.get(type); }
    public int getLoadedProgramCount() {
        return gbuffersPrograms.size() + deferredPasses.size() + compositePasses.size()
                + (shadowProgram != null ? 1 : 0) + (finalPass != null ? 1 : 0);
    }
    public FramebufferManager getFramebufferManager() { return framebufferManager; }
    public Path getShaderPackPath() { return shaderPackPath; }
}
