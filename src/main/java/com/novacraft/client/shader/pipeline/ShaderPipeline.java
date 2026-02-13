package com.novacraft.client.shader.pipeline;

import com.novacraft.forge.ForgeConfigBridge;
import com.novacraft.client.shader.framebuffer.FramebufferManager;
import com.novacraft.client.shader.transform.GlslPatcher;
import com.novacraft.client.shader.transform.GlslPreprocessor;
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
    private final float[] capturedMVInverse = new float[16];
    private final float[] capturedProjInverse = new float[16];
    private float capturedCameraX, capturedCameraY, capturedCameraZ;
    private float capturedSunX, capturedSunY, capturedSunZ;
    private long capturedWorldTime;
    private float capturedRainStrength;
    private float capturedWetness;
    private float capturedFrameTime;
    private float accumulatedFrameTime; // frameTimeCounter: accumulated time since shader load
    private long lastFrameNanos;
    private boolean hasFrameData = false;

    /** Additional captured data for Complementary Shaders uniforms. */
    private float capturedSunAngle;  // raw time fraction (0.0=sunrise, 0.25=noon, 0.5=sunset, 0.75=midnight)
    private float capturedEyeAltitude;
    private int capturedWorldDay;
    private int capturedMoonPhase;

    /** Captured environment data. */
    private int capturedEyeBrightnessX = 0, capturedEyeBrightnessY = 240; // Default: full sky light
    private float capturedScreenBrightness = 0.5f; // Default: mid brightness
    private float capturedFogR = 0.7f, capturedFogG = 0.8f, capturedFogB = 1.0f; // Default: light blue sky fog
    private float capturedSkyR = 0.5f, capturedSkyG = 0.7f, capturedSkyB = 1.0f; // Default blue sky
    private float capturedNightVision = 0.0f;
    private float capturedCenterDepthSmooth = 0.5f; // Updated per-frame from scene FBO center pixel
    private float rawCenterDepth = 0.5f;
    private float capturedFogDensity = 0.01f;
    private float capturedFogStart = 0.0f;
    private float capturedFogEnd = 256.0f;
    private int capturedIsEyeInWater = 0;
    private int capturedHeldItemId = 0;
    private int capturedHeldBlockLightValue = 0;
    private float capturedNear = 0.05f;
    private float capturedFar = 256.0f;

    /** Smoothed eye brightness (exponential moving average). */
    private float smoothedEyeBrightnessX = 0.0f;
    private float smoothedEyeBrightnessY = 240.0f;
    private boolean hasEnvironmentData = false;

    /** Level render phase flag (true during renderLevel, false during GUI). */
    private boolean inLevelRender = false;

    /** Shadow pass state. */
    private boolean shadowPassActive = false;
    private final float[] shadowModelViewMatrix = new float[16];
    private final float[] shadowProjectionMatrix = new float[16];
    private final float[] shadowModelViewInverse = new float[16];
    private final float[] shadowProjectionInverse = new float[16];
    private boolean hasShadowData = false;

    /** Composite flip system state is managed by FramebufferManager.resetCompositeState(). */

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
                ForgeConfigBridge.SHADER.shadowMapResolution.get(),
                ForgeConfigBridge.SHADER.enableShadowPass.get());
        GlslPreprocessor preproc = new GlslPreprocessor(shadersDir, defines);

        int loadedCount = 0;

        // Load shadow program
        if (ForgeConfigBridge.SHADER.enableShadowPass.get()) {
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

        // Parse colortex format declarations from shader sources and recreate
        // textures with the correct GL internal formats (e.g., RGB8 instead of RGBA16F).
        // This is critical: shader packs like Complementary expect specific clamping
        // behavior (RGB8 clamps to [0,1], RGBA16F does not → causes white sky).
        Map<Integer, String> colorFormats = parseColorTextureFormats(shadersDir);
        if (!colorFormats.isEmpty()) {
            framebufferManager.applyColorTextureFormats(colorFormats);
            LOGGER.info("[MCCS] Applied {} colortex format declarations", colorFormats.size());
        }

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

        // Reset composite flip state: readable = scene textures, writable = alt textures
        framebufferManager.resetCompositeState();

        // Periodic heartbeat to detect freezes (every 100 frames)
        if (frameCounter % 100 == 0) {
            LOGGER.info("[MCCS] Heartbeat: frame {}", frameCounter);
        }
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

        // Compute inverse matrices for shader packs
        invertMatrix4(modelView, capturedMVInverse);
        invertMatrix4(projection, capturedProjInverse);

        this.capturedCameraX = cameraX;
        this.capturedCameraY = cameraY;
        this.capturedCameraZ = cameraZ;

        // Compute sun direction in view space (Iris convention: sun moves in X-Y plane)
        // The shader's vertex shader computes: vec3(-sin(ang), cos(ang) * sunRotationData, ...)
        // We replicate that here with sunPathRotation = 0 (default):
        //   world direction = (-sin(sunAngle), cos(sunAngle), 0)
        float sunWorldX = -(float) Math.sin(sunAngle);
        float sunWorldY = (float) Math.cos(sunAngle);
        float sunWorldZ = 0.0f;
        // Transform sun direction by the rotation part of modelView (upper-left 3x3)
        capturedSunX = modelView[0] * sunWorldX + modelView[4] * sunWorldY + modelView[8]  * sunWorldZ;
        capturedSunY = modelView[1] * sunWorldX + modelView[5] * sunWorldY + modelView[9]  * sunWorldZ;
        capturedSunZ = modelView[2] * sunWorldX + modelView[6] * sunWorldY + modelView[10] * sunWorldZ;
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

        // Store sunAngle uniform as celestialAngle (Iris/OptiFine convention):
        //   MC's getTimeOfDay() with cosine smoothing.
        //   0.0 ≈ sunrise, ~0.215 ≈ noon, 0.5 ≈ sunset, ~0.785 ≈ midnight.
        // MUST match the base angle used for sunPosition computation (sunAngle parameter = celestialAngle * 2π).
        // If sunAngle uniform and sunPosition disagree, the shader's atmospheric scattering
        // produces incorrect sky colors (white sky, wrong lighting gradient).
        this.capturedSunAngle = sunAngle / (float)(Math.PI * 2.0);

        // Compute frame time (delta) and accumulated time (frameTimeCounter)
        long now = System.nanoTime();
        if (lastFrameNanos > 0) {
            capturedFrameTime = (now - lastFrameNanos) / 1_000_000_000.0f;
            accumulatedFrameTime += capturedFrameTime;
        }
        lastFrameNanos = now;

        hasFrameData = true;
    }

    /**
     * Capture environment data for lighting uniforms.
     * Called from GameRendererMixin after captureFrameData().
     *
     * @param eyeBrightnessX block light at camera (0-240)
     * @param eyeBrightnessY sky light at camera (0-240)
     * @param screenBrightness Options.gamma (0.0-1.0+)
     * @param fogR fog color red (0-1)
     * @param fogG fog color green (0-1)
     * @param fogB fog color blue (0-1)
     * @param fogStart fog start distance
     * @param fogEnd fog end distance
     * @param skyR sky color red (0-1)
     * @param skyG sky color green (0-1)
     * @param skyB sky color blue (0-1)
     * @param nightVision night vision strength (0.0-1.0)
     * @param near near clip plane distance
     * @param far far clip plane distance (render distance in blocks)
     * @param isEyeInWater 0=air, 1=water, 2=lava
     * @param heldItemId simplified held item ID
     * @param heldBlockLightValue held item light emission (0-15)
     */
    public void captureEnvironmentData(int eyeBrightnessX, int eyeBrightnessY,
                                        float screenBrightness,
                                        float fogR, float fogG, float fogB,
                                        float fogStart, float fogEnd,
                                        float skyR, float skyG, float skyB,
                                        float nightVision,
                                        float near, float far,
                                        int isEyeInWater,
                                        int heldItemId, int heldBlockLightValue,
                                        int moonPhase, float eyeAltitude, int worldDay) {
        this.capturedEyeBrightnessX = eyeBrightnessX;
        this.capturedEyeBrightnessY = eyeBrightnessY;
        this.capturedMoonPhase = moonPhase;
        this.capturedEyeAltitude = eyeAltitude;
        this.capturedWorldDay = worldDay;
        this.capturedScreenBrightness = screenBrightness;
        this.capturedFogR = fogR;
        this.capturedFogG = fogG;
        this.capturedFogB = fogB;

        // MC sets fogStart to Float.MAX_VALUE when fog is disabled (clear weather, no water).
        // Passing this raw to mccs_Fog.start breaks shader fog calculations:
        //   fogScale = 1/(end - start) = 0 → clamp((end - dist) * 0, 0, 1) = 0 → full fog.
        // Fix: substitute "no visible fog" defaults (start=0, end=far distance).
        if (fogStart > 1e30f || fogStart >= fogEnd) {
            this.capturedFogStart = 0.0f;
            this.capturedFogEnd = Math.max(far, 256.0f);
        } else {
            this.capturedFogStart = fogStart;
            this.capturedFogEnd = fogEnd;
        }
        this.capturedSkyR = skyR;
        this.capturedSkyG = skyG;
        this.capturedSkyB = skyB;
        this.capturedNightVision = nightVision;
        this.capturedNear = near;
        this.capturedFar = far;
        this.capturedIsEyeInWater = isEyeInWater;
        this.capturedHeldItemId = heldItemId;
        this.capturedHeldBlockLightValue = heldBlockLightValue;

        // Fog density: approximate from corrected fog start/end for exponential fog shaders
        float fogRange = this.capturedFogEnd - this.capturedFogStart;
        this.capturedFogDensity = fogRange > 0 ? 2.0f / fogRange : 0.01f;

        // Exponential smoothing for eyeBrightnessSmooth
        // Smoothing factor: lower = smoother. Iris uses ~0.1 per frame at 60fps.
        float smoothFactor = hasEnvironmentData ? 0.1f : 1.0f; // Instant on first frame
        smoothedEyeBrightnessX += (eyeBrightnessX - smoothedEyeBrightnessX) * smoothFactor;
        smoothedEyeBrightnessY += (eyeBrightnessY - smoothedEyeBrightnessY) * smoothFactor;

        hasEnvironmentData = true;

        // Log when underwater state changes (critical for debugging underwater rendering)
        if (isEyeInWater != this.capturedIsEyeInWater || frameCounter <= 3) {
            if (isEyeInWater != 0 || frameCounter <= 3) {
                LOGGER.info("[MCCS] Frame {} isEyeInWater: {} → {}, fog=({},{},{}), fogStart={}, fogEnd={}, fogDensity={}, fogScale={}",
                        frameCounter,
                        this.capturedIsEyeInWater != isEyeInWater ? this.capturedIsEyeInWater : "-",
                        isEyeInWater,
                        fogR, fogG, fogB, fogStart, fogEnd, this.capturedFogDensity,
                        fogRange > 0 ? 1.0f / fogRange : 0.0f);
            }
        }

        if (frameCounter == 1) {
            LOGGER.info("[MCCS] Environment: eyeBri=({},{}), smooth=({},{}), screen={}, fog=({},{},{}), sky=({},{},{}), nv={}, near={}, far={}, water={}",
                    eyeBrightnessX, eyeBrightnessY,
                    (int) smoothedEyeBrightnessX, (int) smoothedEyeBrightnessY,
                    screenBrightness,
                    fogR, fogG, fogB,
                    skyR, skyG, skyB,
                    nightVision, near, far, isEyeInWater);
            LOGGER.info("[MCCS] Additional: sunAngle={}, eyeAlt={}, worldDay={}, moonPhase={}, accTime={}",
                    capturedSunAngle, capturedEyeAltitude, capturedWorldDay, capturedMoonPhase, accumulatedFrameTime);
        }
    }

    /**
     * Read the depth at screen center from the scene FBO and update centerDepthSmooth.
     * Uses exponential smoothing (Iris convention: ~1/6 per frame at 60fps).
     * Must be called after gbuffers rendering but before composite passes.
     */
    public void updateCenterDepthSmooth() {
        if (!loaded || !frameActive) return;

        int cx = framebufferManager.getSceneWidth() / 2;
        int cy = framebufferManager.getSceneHeight() / 2;

        // Read center depth from scene FBO
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, framebufferManager.getSceneFbo());
        float[] depthBuf = new float[1];
        GL11.glReadPixels(cx, cy, 1, 1, GL11.GL_DEPTH_COMPONENT, GL11.GL_FLOAT, depthBuf);
        rawCenterDepth = depthBuf[0];

        // Exponential smoothing: lower factor = smoother transition
        // Iris uses ~1/6 per frame (≈ 0.167 at 60fps, slower at higher fps)
        float smoothFactor = frameCounter <= 1 ? 1.0f : 1.0f / 6.0f;
        capturedCenterDepthSmooth += (rawCenterDepth - capturedCenterDepthSmooth) * smoothFactor;

        // Drain GL errors from readback
        while (GL11.glGetError() != 0) { /* drain */ }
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

        // Sun direction in world space (Iris convention: sun moves in X-Y plane)
        float sunDirX = -(float) Math.sin(sunAngle);
        float sunDirY = (float) Math.cos(sunAngle);
        float sunDirZ = 0.0f;

        // Shadow model-view: rotation-only look-at from sun direction toward origin
        computeShadowLookAt(sunDirX, sunDirY, sunDirZ, shadowModelViewMatrix);

        // Shadow projection: orthographic covering shadow distance
        computeOrtho(-shadowDist, shadowDist, -shadowDist, shadowDist,
                -shadowDist * 4.0f, shadowDist * 4.0f, shadowProjectionMatrix);

        // Compute inverses for shadow.vsh:
        // position = shadowModelViewInverse * shadowProjectionInverse * ftransform()
        invertMatrix4(shadowModelViewMatrix, shadowModelViewInverse);
        invertMatrix4(shadowProjectionMatrix, shadowProjectionInverse);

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

    private static void invertMatrix4(float[] src, float[] dst) {
        float a00 = src[0], a01 = src[1], a02 = src[2], a03 = src[3];
        float a10 = src[4], a11 = src[5], a12 = src[6], a13 = src[7];
        float a20 = src[8], a21 = src[9], a22 = src[10], a23 = src[11];
        float a30 = src[12], a31 = src[13], a32 = src[14], a33 = src[15];
        float b00 = a00 * a11 - a01 * a10, b01 = a00 * a12 - a02 * a10;
        float b02 = a00 * a13 - a03 * a10, b03 = a01 * a12 - a02 * a11;
        float b04 = a01 * a13 - a03 * a11, b05 = a02 * a13 - a03 * a12;
        float b06 = a20 * a31 - a21 * a30, b07 = a20 * a32 - a22 * a30;
        float b08 = a20 * a33 - a23 * a30, b09 = a21 * a32 - a22 * a31;
        float b10 = a21 * a33 - a23 * a31, b11 = a22 * a33 - a23 * a32;
        float det = b00 * b11 - b01 * b10 + b02 * b09 + b03 * b08 - b04 * b07 + b05 * b06;
        if (Math.abs(det) < 1e-10f) { System.arraycopy(IDENTITY_MATRIX, 0, dst, 0, 16); return; }
        float inv = 1.0f / det;
        dst[0]  = ( a11*b11 - a12*b10 + a13*b09)*inv; dst[1]  = (-a01*b11 + a02*b10 - a03*b09)*inv;
        dst[2]  = ( a31*b05 - a32*b04 + a33*b03)*inv; dst[3]  = (-a21*b05 + a22*b04 - a23*b03)*inv;
        dst[4]  = (-a10*b11 + a12*b08 - a13*b07)*inv; dst[5]  = ( a00*b11 - a02*b08 + a03*b07)*inv;
        dst[6]  = (-a30*b05 + a32*b02 - a33*b01)*inv; dst[7]  = ( a20*b05 - a22*b02 + a23*b01)*inv;
        dst[8]  = ( a10*b10 - a11*b08 + a13*b06)*inv; dst[9]  = (-a00*b10 + a01*b08 - a03*b06)*inv;
        dst[10] = ( a30*b04 - a31*b02 + a33*b00)*inv; dst[11] = (-a20*b04 + a21*b02 - a23*b00)*inv;
        dst[12] = (-a10*b09 + a11*b07 - a12*b06)*inv; dst[13] = ( a00*b09 - a01*b07 + a02*b06)*inv;
        dst[14] = (-a30*b03 + a31*b01 - a32*b00)*inv; dst[15] = ( a20*b03 - a21*b01 + a22*b00)*inv;
    }

    /**
     * Apply captured frame data uniforms to a shader program.
     * Used by ShaderBridge to set uniforms on gbuffers programs during MC rendering.
     */
    public void applyFrameDataToProgram(ShaderPass program) {
        // Always set viewport dimensions and frame counter — these are available from frame 1.
        // Critical: Complementary Shaders' TAAJitter divides by viewWidth/viewHeight.
        // If these are 0 (uninitialized), vertices get NaN positions → 0 fragments.
        program.setFrameUniforms(
                framebufferManager.getSceneWidth(),
                framebufferManager.getSceneHeight(),
                frameCounter, accumulatedFrameTime,
                capturedWorldTime, capturedRainStrength, capturedWetness);
        if (hasFrameData) {
            program.setCameraPosition(capturedCameraX, capturedCameraY, capturedCameraZ);
            program.setSunMoonPosition(capturedSunX, capturedSunY, capturedSunZ,
                    -capturedSunX, -capturedSunY, -capturedSunZ);
        } else {
            // Provide non-zero defaults to prevent NaN from normalize(vec3(0)) in shaders.
            // Default sun direction: straight up (noon-ish) in view space.
            program.setCameraPosition(0, 64, 0);
            program.setSunMoonPosition(0, 1, 0, 0, -1, 0);
        }
        if (hasShadowData) {
            program.setShadowMatrices(shadowModelViewMatrix, shadowProjectionMatrix);
            program.setShadowInverseMatrices(shadowModelViewInverse, shadowProjectionInverse);
        }
        applyEnvironmentUniforms(program);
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

        // Diagnostic: sample scene FBO (gbuffer output) BEFORE deferred processing
        if (frameCounter <= 3) {
            diagReadSceneFbo(viewWidth, viewHeight, "pre-deferred");
        }

        executePassList(deferredPasses, viewWidth, viewHeight);

        // Diagnostic: sample composite readable after deferred
        if (frameCounter <= 3) {
            diagReadCompositeReadable(viewWidth, viewHeight, "post-deferred");
        }
    }

    /**
     * Execute composite passes.
     */
    public void executeCompositePasses(float viewWidth, float viewHeight) {
        if (!loaded || compositePasses.isEmpty()) return;
        executePassList(compositePasses, viewWidth, viewHeight);

        // Diagnostic: sample composite readable after all composite passes
        if (frameCounter <= 3) {
            diagReadCompositeReadable(viewWidth, viewHeight, "post-composite");
        }
    }

    /**
     * Diagnostic: read sky pixel (top of screen) from the scene FBO (colortex0, colortex6, depth).
     * Uses 3/4 height (top quarter) where sky is likely visible instead of center (which may hit terrain).
     */
    private void diagReadSceneFbo(float viewWidth, float viewHeight, String label) {
        int cx = (int)(viewWidth / 2);
        int cy = (int)(viewHeight * 3 / 4);  // top quarter of screen (OpenGL: Y=0 is bottom)
        java.nio.FloatBuffer buf = org.lwjgl.BufferUtils.createFloatBuffer(4);

        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, framebufferManager.getSceneFbo());

        // Read colortex0 (attachment 0 = color)
        GL11.glReadBuffer(GL30.GL_COLOR_ATTACHMENT0);
        GL11.glReadPixels(cx, cy, 1, 1, GL11.GL_RGBA, GL11.GL_FLOAT, buf);
        float c0r = buf.get(0), c0g = buf.get(1), c0b = buf.get(2), c0a = buf.get(3);

        // Read colortex1 (attachment 1 = normals for some packs)
        buf.clear();
        GL11.glReadBuffer(GL30.GL_COLOR_ATTACHMENT1);
        GL11.glReadPixels(cx, cy, 1, 1, GL11.GL_RGBA, GL11.GL_FLOAT, buf);
        float c1r = buf.get(0), c1g = buf.get(1), c1b = buf.get(2), c1a = buf.get(3);

        // Read colortex6 (attachment 6 = normals for Complementary)
        buf.clear();
        GL11.glReadBuffer(GL30.GL_COLOR_ATTACHMENT6);
        GL11.glReadPixels(cx, cy, 1, 1, GL11.GL_RGBA, GL11.GL_FLOAT, buf);
        float c6r = buf.get(0), c6g = buf.get(1), c6b = buf.get(2), c6a = buf.get(3);

        // Read depth
        buf.clear();
        GL11.glReadPixels(cx, cy, 1, 1, GL11.GL_DEPTH_COMPONENT, GL11.GL_FLOAT, buf);
        float depth = buf.get(0);

        LOGGER.info("[MCCS] Diag {} frame {}: ct0=({},{},{},{}), ct1=({},{},{},{}), ct6=({},{},{},{}), depth={}",
                label, frameCounter,
                c0r, c0g, c0b, c0a, c1r, c1g, c1b, c1a, c6r, c6g, c6b, c6a, depth);
        // Drain any errors from readback
        while (GL11.glGetError() != 0) { /* drain */ }
    }

    /**
     * Diagnostic: read sky pixel (top of screen) from the current composite readable colortex0.
     */
    private void diagReadCompositeReadable(float viewWidth, float viewHeight, String label) {
        int cx = (int)(viewWidth / 2);
        int cy = (int)(viewHeight * 3 / 4);  // top quarter
        java.nio.FloatBuffer buf = org.lwjgl.BufferUtils.createFloatBuffer(4);

        // Bind the composite readable colortex0 to a temporary FBO for readback
        int readTex = framebufferManager.getCompositeReadTexture(0);
        int tmpFbo = GL30.glGenFramebuffers();
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, tmpFbo);
        GL30.glFramebufferTexture2D(GL30.GL_READ_FRAMEBUFFER,
                GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, readTex, 0);
        GL11.glReadBuffer(GL30.GL_COLOR_ATTACHMENT0);
        GL11.glReadPixels(cx, cy, 1, 1, GL11.GL_RGBA, GL11.GL_FLOAT, buf);
        GL30.glDeleteFramebuffers(tmpFbo);

        LOGGER.info("[MCCS] Diag {} frame {}: ct0=({},{},{},{})",
                label, frameCounter, buf.get(0), buf.get(1), buf.get(2), buf.get(3));
        while (GL11.glGetError() != 0) { /* drain */ }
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

        for (int passIdx = 0; passIdx < passes.size(); passIdx++) {
            CompositeProgram pass = passes.get(passIdx);
            int[] drawBufferIndices = pass.getDrawBufferIndices();

            if (frameCounter == 1) {
                LOGGER.info("[MCCS] Frame {} executing pass {}/{}: {} DRAWBUFFERS:{}",
                        frameCounter, passIdx + 1, passes.size(), pass.getName(),
                        drawBufferIndicesToString(drawBufferIndices));
            }

            // Configure composite FBO: attach writable textures, set draw buffers
            framebufferManager.setupCompositePass(drawBufferIndices);

            // Bind program and set uniforms
            pass.bind();
            pass.bindSamplerUnits();

            // Bind colortex0-3 from composite readable textures (reflects flip state)
            // and depth/shadow textures from the scene FBO
            bindCompositeInputTextures(pass);

            // Set matrices and frame uniforms from captured data.
            // IMPORTANT: Composite/deferred passes render a full-screen quad with vertices in clip space.
            // The compat matrices (mccs_ModelViewProjectionMatrix etc., used by ftransform()) MUST be
            // identity so the quad covers the viewport. The Iris-style matrices (gbufferModelView etc.)
            // are set to camera matrices for fragment shader calculations (lighting, view direction, etc.)
            if (hasFrameData) {
                pass.setIrisMatrices(capturedModelView, capturedProjection, capturedMVP);
                pass.setCompatMatrices(IDENTITY_MATRIX, IDENTITY_MATRIX, IDENTITY_MATRIX);
                pass.setInverseMatrices(capturedMVInverse, capturedProjInverse);
                pass.setCameraPosition(capturedCameraX, capturedCameraY, capturedCameraZ);
                pass.setSunMoonPosition(capturedSunX, capturedSunY, capturedSunZ,
                        -capturedSunX, -capturedSunY, -capturedSunZ);
                pass.setFrameUniforms(viewWidth, viewHeight, frameCounter,
                        accumulatedFrameTime, capturedWorldTime, capturedRainStrength, capturedWetness);
            } else {
                pass.setIrisMatrices(IDENTITY_MATRIX, IDENTITY_MATRIX, IDENTITY_MATRIX);
                pass.setCompatMatrices(IDENTITY_MATRIX, IDENTITY_MATRIX, IDENTITY_MATRIX);
                pass.setInverseMatrices(IDENTITY_MATRIX, IDENTITY_MATRIX);
                pass.setFrameUniforms(viewWidth, viewHeight, frameCounter, 0, 0, 0, 0);
            }
            if (hasShadowData) {
                pass.setShadowMatrices(shadowModelViewMatrix, shadowProjectionMatrix);
                pass.setShadowInverseMatrices(shadowModelViewInverse, shadowProjectionInverse);
            }
            pass.setTextureMatrix(0, IDENTITY_MATRIX);
            applyEnvironmentUniforms(pass);

            // Render and unbind
            pass.renderFullScreenQuad();
            pass.unbind();

            // Check for GL errors after each pass (first frame only)
            if (frameCounter == 1) {
                int err = GL11.glGetError();
                if (err != 0) {
                    LOGGER.error("[MCCS] GL error after pass {}: 0x{}", pass.getName(), Integer.toHexString(err));
                }
            }

            // Flip readable/writable textures for the indices this pass wrote to
            framebufferManager.flipCompositeTextures(drawBufferIndices);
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
        org.lwjgl.opengl.GL20.glDrawBuffers(new int[]{GL30.GL_COLOR_ATTACHMENT0});
        GL11.glViewport(0, 0, (int) viewWidth, (int) viewHeight);

        // Reset GL state for clean rendering
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glDisable(GL11.GL_SCISSOR_TEST);
        GL11.glDisable(GL11.GL_STENCIL_TEST);
        GL11.glDisable(GL30.GL_RASTERIZER_DISCARD);
        GL11.glColorMask(true, true, true, true);
        GL11.glDepthMask(false);

        // Diagnostic: log FBO info on first frame only (temp FBO readback is expensive)
        if (frameCounter == 1) {
            LOGGER.info("[MCCS] executeFinalPass frame {}: FBO={}, viewport={}x{}",
                    frameCounter, targetFbo, (int) viewWidth, (int) viewHeight);
        }

        // Bind program first so uniforms can be set
        finalPass.bind();
        finalPass.bindSamplerUnits();

        // Bind colortex0-3 from composite readable textures (final state after all passes)
        // and depth/shadow textures from the scene FBO
        bindCompositeInputTextures(finalPass);

        // Set matrices and frame uniforms from captured data.
        // Compat matrices (mccs_*) = identity for full-screen quad positioning via ftransform().
        // Iris matrices (gbuffer*) = camera matrices for fragment shader calculations.
        if (hasFrameData) {
            finalPass.setIrisMatrices(capturedModelView, capturedProjection, capturedMVP);
            finalPass.setCompatMatrices(IDENTITY_MATRIX, IDENTITY_MATRIX, IDENTITY_MATRIX);
            finalPass.setInverseMatrices(capturedMVInverse, capturedProjInverse);
            finalPass.setCameraPosition(capturedCameraX, capturedCameraY, capturedCameraZ);
            finalPass.setSunMoonPosition(capturedSunX, capturedSunY, capturedSunZ,
                    -capturedSunX, -capturedSunY, -capturedSunZ);
            finalPass.setFrameUniforms(viewWidth, viewHeight, frameCounter,
                    accumulatedFrameTime, capturedWorldTime, capturedRainStrength, capturedWetness);
        } else {
            finalPass.setIrisMatrices(IDENTITY_MATRIX, IDENTITY_MATRIX, IDENTITY_MATRIX);
            finalPass.setCompatMatrices(IDENTITY_MATRIX, IDENTITY_MATRIX, IDENTITY_MATRIX);
            finalPass.setInverseMatrices(IDENTITY_MATRIX, IDENTITY_MATRIX);
            finalPass.setFrameUniforms(viewWidth, viewHeight, frameCounter, 0, 0, 0, 0);
        }
        if (hasShadowData) {
            finalPass.setShadowMatrices(shadowModelViewMatrix, shadowProjectionMatrix);
            finalPass.setShadowInverseMatrices(shadowModelViewInverse, shadowProjectionInverse);
        }
        finalPass.setTextureMatrix(0, IDENTITY_MATRIX);
        applyEnvironmentUniforms(finalPass);

        // Check GL errors before draw
        while (GL11.glGetError() != 0) { /* drain pre-draw errors */ }

        finalPass.renderFullScreenQuad();

        // Diagnostic: verify final pass output on first frame only
        if (frameCounter == 1) {
            int drawErr = GL11.glGetError();
            GL11.glFinish();
            java.nio.FloatBuffer diagBuf = org.lwjgl.BufferUtils.createFloatBuffer(4);
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, targetFbo);
            GL11.glReadPixels((int)(viewWidth / 2), (int)(viewHeight * 3 / 4), 1, 1,
                    GL11.GL_RGBA, GL11.GL_FLOAT, diagBuf);
            LOGGER.info("[MCCS] executeFinalPass frame {}: pixel=({},{},{},{}), err=0x{}",
                    frameCounter, diagBuf.get(0), diagBuf.get(1), diagBuf.get(2), diagBuf.get(3),
                    Integer.toHexString(drawErr));
        }

        finalPass.unbind();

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
     * Reset per-frame pipeline state without unloading the shader pack.
     * Called when leaving a world (setLevel(null)) to prevent stale shader
     * output from persisting on the title screen.
     */
    public void resetFrameState() {
        frameActive = false;
        hasFrameData = false;
        hasEnvironmentData = false;
        hasShadowData = false;
        savedMainFboId = -1;
        inLevelRender = false;
    }

    /**
     * Execute the built-in passthrough final pass.
     * Simply copies colortex0 (blitted mainRenderTarget) to the target framebuffer.
     * Used when composite/deferred passes cannot run (no gbuffer data available).
     */
    public void executePassthroughFinal(float viewWidth, float viewHeight, int targetFbo) {
        if (passthroughFinal == null) return;

        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, targetFbo);
        org.lwjgl.opengl.GL20.glDrawBuffers(new int[]{GL30.GL_COLOR_ATTACHMENT0});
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

        // Bind colortex0 from composite readable texture (= scene colortex0 if no composite ran)
        bindCompositeInputTextures(passthroughFinal);

        passthroughFinal.renderFullScreenQuad();
        passthroughFinal.unbind();

        // Restore GL state for Minecraft's subsequent rendering (GUI, etc.)
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glDepthMask(true);

        if (frameCounter <= 1) {
            LOGGER.info("[MCCS] Passthrough final: frame={}, targetFBO={}, size={}x{}",
                    frameCounter, targetFbo, (int) viewWidth, (int) viewHeight);
        }
    }

    // ===== Loading helpers =====

    private ShadowProgram loadShadowProgram(Path shadersDir, GlslPreprocessor preproc) {
        String vertSrc = loadShaderSource(shadersDir, "shadow.vsh", preproc);
        String fragSrc = loadShaderSource(shadersDir, "shadow.fsh", preproc);
        if (vertSrc == null || fragSrc == null) return null;

        ShadowProgram program = new ShadowProgram(ForgeConfigBridge.SHADER.shadowMapResolution.get());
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

        // Parse DRAWBUFFERS directive from fragment shader source (longest match
        // handles multiple conditional directives like DRAWBUFFERS:0 / DRAWBUFFERS:0361).
        int[] drawBuffers = CompositeProgram.parseDrawBuffersLongest(fragSrc);

        GbuffersProgram program = new GbuffersProgram(type, false);
        program.setDrawBufferIndices(drawBuffers);

        LOGGER.info("[MCCS] {} DRAWBUFFERS:{}", type.getFileName(), drawBufferIndicesToString(drawBuffers));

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

        // Parse DRAWBUFFERS directive from fragment shader source
        int[] drawBuffers = CompositeProgram.parseDrawBuffers(fragSrc);

        CompositeProgram program = new CompositeProgram(stage);
        program.setDrawBufferIndices(drawBuffers);

        LOGGER.info("[MCCS] {} DRAWBUFFERS:{}", stage.getFileName(), drawBufferIndicesToString(drawBuffers));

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
     * Parse colortex format declarations from shader pack sources.
     * Scans .fsh and .vsh files in the shaders/ directory for:
     *   const int colortexNFormat = FORMAT;
     *   const int gauxNFormat = FORMAT;  (gaux1-4 = colortex4-7)
     *
     * These declarations are typically inside block comments (/* ... *​/) but are
     * still parsed — this follows the Iris/OptiFine convention where the host
     * application reads format hints from commented-out GLSL constants.
     */
    private Map<Integer, String> parseColorTextureFormats(Path shadersDir) {
        Map<Integer, String> formats = new LinkedHashMap<>();
        java.util.regex.Pattern pattern = java.util.regex.Pattern.compile(
                "const\\s+int\\s+(?:colortex(\\d+)|gaux(\\d))Format\\s*=\\s*(\\w+)");

        // Scan all .fsh and .vsh files in the shaders/ root directory
        try (java.util.stream.Stream<Path> files = Files.walk(shadersDir, 1)) {
            files.filter(p -> {
                String name = p.getFileName().toString();
                return name.endsWith(".fsh") || name.endsWith(".vsh");
            }).forEach(file -> {
                try {
                    String content = Files.readString(file);
                    java.util.regex.Matcher matcher = pattern.matcher(content);
                    while (matcher.find()) {
                        int index;
                        if (matcher.group(1) != null) {
                            index = Integer.parseInt(matcher.group(1));
                        } else {
                            // gaux1-4 maps to colortex4-7
                            index = Integer.parseInt(matcher.group(2)) + 3;
                        }
                        String formatName = matcher.group(3);
                        formats.putIfAbsent(index, formatName);
                    }
                } catch (IOException e) {
                    LOGGER.warn("Failed to read shader for format parsing: {}", file.getFileName(), e);
                }
            });
        } catch (IOException e) {
            LOGGER.warn("Failed to scan shaders directory for format declarations", e);
        }

        return formats;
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

    /**
     * Bind scene textures directly (for gbuffers programs that read raw scene data).
     */
    private void bindSceneTextures(ShaderPass pass) {
        for (int i = 0; i < 4; i++) {
            framebufferManager.bindColorTexture(i, 4 + i);
        }
        for (int i = 0; i < 3; i++) {
            framebufferManager.bindDepthTexture(i, 20 + i);
        }
        framebufferManager.bindShadowTexture(0, 23);
        framebufferManager.bindShadowTexture(0, 24);  // shadowtex1 = same as shadowtex0
        framebufferManager.bindShadowColor(0, 25);
        framebufferManager.bindShadowColor(1, 26);
        framebufferManager.bindNoiseTexture(27);
    }

    /**
     * Bind composite input textures for composite/deferred/final passes.
     * Colortex0-3 come from the composite flip system (reflects output of prior passes),
     * while depth and shadow textures come from the scene FBO.
     */
    private void bindCompositeInputTextures(ShaderPass pass) {
        // Colortex0-7: use composite readable textures (scene data or prior pass output)
        for (int i = 0; i < 8; i++) {
            framebufferManager.bindCompositeReadTexture(i, 4 + i);
        }
        // Depth and shadow: always from scene FBO
        for (int i = 0; i < 3; i++) {
            framebufferManager.bindDepthTexture(i, 20 + i);
        }
        // Bind shadowTex0 for BOTH shadowtex0 and shadowtex1.
        // We don't have a separate opaque-only shadow pass, so both use the same depth.
        // shadowTex0 has GL_COMPARE_REF_TO_TEXTURE which matches sampler2DShadow declarations.
        framebufferManager.bindShadowTexture(0, 23);
        framebufferManager.bindShadowTexture(0, 24);  // shadowtex1 = same as shadowtex0
        framebufferManager.bindShadowColor(0, 25);
        framebufferManager.bindShadowColor(1, 26);
        // Noise texture for noisetex sampler
        framebufferManager.bindNoiseTexture(27);
    }

    /**
     * Apply all environment uniforms to a shader pass.
     * Uses smoothed brightness for eyeBrightnessSmooth.
     */
    private void applyEnvironmentUniforms(ShaderPass pass) {
        pass.setEnvironmentUniforms(
                capturedEyeBrightnessX, capturedEyeBrightnessY,
                (int) smoothedEyeBrightnessX, (int) smoothedEyeBrightnessY,
                capturedScreenBrightness,
                capturedFogR, capturedFogG, capturedFogB,
                capturedFogDensity,
                capturedFogStart, capturedFogEnd,
                capturedSkyR, capturedSkyG, capturedSkyB,
                capturedNightVision, capturedCenterDepthSmooth,
                capturedNear, capturedFar,
                capturedIsEyeInWater,
                capturedHeldItemId, capturedHeldBlockLightValue);
        applyAdditionalUniforms(pass);
    }

    private void applyAdditionalUniforms(ShaderPass pass) {
        // Compute derived values for Complementary Shaders
        float isDry = 1.0f - capturedRainStrength;
        float isRainy = capturedRainStrength;
        float isSnowy = 0.0f; // No biome snow detection yet

        // Cave detection: estimate from smoothed sky light.
        // If sky light is very low, player is likely in a cave.
        float isEyeInCave = smoothedEyeBrightnessY < 32 ? 1.0f : 0.0f;

        float blindFactor = 0.0f;  // No blindness detection yet
        float darknessFactor = 0.0f; // No darkness detection yet

        pass.setAdditionalUniforms(
                capturedSunAngle, // celestial angle 0.0-1.0
                framebufferManager.getSceneHeight() > 0 ? (float) framebufferManager.getSceneWidth() / framebufferManager.getSceneHeight() : 1.0f,
                capturedEyeAltitude,
                capturedWorldDay,
                capturedMoonPhase,
                capturedRainStrength, // rainStrengthS ≈ rainStrength (smoothed approximation)
                isDry, isRainy, isSnowy,
                isEyeInCave, blindFactor, darknessFactor);
    }

    /**
     * Convert draw buffer indices to string for logging (e.g., {1,2} → "12").
     */
    private static String drawBufferIndicesToString(int[] indices) {
        StringBuilder sb = new StringBuilder();
        for (int idx : indices) sb.append(idx);
        return sb.toString();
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
    public float[] getCapturedModelView() { return capturedModelView; }
    public float[] getCapturedProjection() { return capturedProjection; }
    public float[] getShadowModelViewInverse() { return shadowModelViewInverse; }
    public float[] getShadowProjectionInverse() { return shadowProjectionInverse; }
}
