package com.novacraft.client.shader.pipeline;

import com.novacraft.client.shader.transform.GlslPatcher;
import com.mojang.logging.LogUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;
import org.slf4j.Logger;

/**
 * Base class for a compiled shader program in the pipeline.
 * Handles compilation, linking, uniform management, and GL 4.1 patching.
 */
public class ShaderPass {

    private static final Logger LOGGER = LogUtils.getLogger();

    private final String name;
    private int programId;
    private int vertexShader;
    private int fragmentShader;
    private boolean compiled = false;

    // Common uniform locations (Iris/OptiFine naming)
    protected int uModelViewMatrix = -1;
    protected int uProjectionMatrix = -1;
    protected int uModelViewProjectionMatrix = -1;
    protected int uNormalMatrix = -1;
    protected int uModelViewMatrixInverse = -1;
    protected int uProjectionMatrixInverse = -1;

    // GLSL 130 compatibility uniform locations (mccs_ prefixed)
    protected int uCompatModelViewMatrix = -1;
    protected int uCompatProjectionMatrix = -1;
    protected int uCompatModelViewProjectionMatrix = -1;
    protected int uCompatNormalMatrix = -1;
    protected int uCompatTextureMatrix = -1;
    protected int uCompatTextureMatrix1 = -1;
    protected int uCameraPosition = -1;
    protected int uSunPosition = -1;
    protected int uMoonPosition = -1;
    protected int uShadowModelView = -1;
    protected int uShadowProjection = -1;
    protected int uShadowModelViewInverse = -1;
    protected int uShadowProjectionInverse = -1;
    protected int uViewWidth = -1;
    protected int uViewHeight = -1;
    protected int uFrameCounter = -1;
    protected int uFrameTime = -1;
    protected int uWorldTime = -1;
    protected int uRainStrength = -1;
    protected int uWetness = -1;
    protected int uFrameMod8 = -1;

    // Lighting and environment uniforms
    protected int uEyeBrightness = -1;
    protected int uEyeBrightnessSmooth = -1;
    protected int uScreenBrightness = -1;
    protected int uFogColor = -1;
    protected int uFogDensity = -1;

    // GLSL 130 gl_Fog compatibility (mccs_Fog struct members)
    protected int uFogStructColor = -1;
    protected int uFogStructDensity = -1;
    protected int uFogStructStart = -1;
    protected int uFogStructEnd = -1;
    protected int uFogStructScale = -1;
    protected int uSkyColor = -1;
    protected int uNightVision = -1;
    protected int uCenterDepthSmooth = -1;
    protected int uNear = -1;
    protected int uFar = -1;
    protected int uIsEyeInWater = -1;
    protected int uHeldItemId = -1;
    protected int uHeldItemId2 = -1;
    protected int uHeldBlockLightValue = -1;
    protected int uHeldBlockLightValue2 = -1;

    // Additional uniforms required by Complementary Shaders
    protected int uSunAngle = -1;
    protected int uAspectRatio = -1;
    protected int uEyeAltitude = -1;
    protected int uWorldDay = -1;
    protected int uMoonPhase = -1;
    protected int uRainStrengthS = -1;
    protected int uIsDry = -1;
    protected int uIsRainy = -1;
    protected int uIsSnowy = -1;
    protected int uIsEyeInCave = -1;
    protected int uBlindFactor = -1;
    protected int uDarknessFactor = -1;
    protected int uNoisetex = -1;

    // Entity uniform
    protected int uEntityColor = -1;

    // Texture sampler locations
    protected int uTexture = -1;
    protected int uLightmap = -1;
    protected int uNormals = -1;
    protected int uSpecular = -1;
    protected int[] uColortex = new int[16];
    protected int[] uDepthtex = new int[3];
    protected int[] uShadowtex = new int[2];
    protected int[] uShadowcolor = new int[2];

    public ShaderPass(String name) {
        this.name = name;
    }

    /**
     * Compile and link the shader program.
     *
     * @param vertexSource   GLSL vertex shader source (already preprocessed)
     * @param fragmentSource GLSL fragment shader source (already preprocessed)
     * @return true if compilation and linking succeeded
     */
    public boolean compile(String vertexSource, String fragmentSource) {
        // Apply GL 4.1 patches
        GlslPatcher.PatchResult vertResult = GlslPatcher.patch(vertexSource, name + ".vsh");
        GlslPatcher.PatchResult fragResult = GlslPatcher.patch(fragmentSource, name + ".fsh");

        for (String w : vertResult.warnings()) LOGGER.warn("[{}] {}", name, w);
        for (String w : fragResult.warnings()) LOGGER.warn("[{}] {}", name, w);

        // Dump patched shader source for debugging (key shaders only)
        if (name.equals("final") || name.startsWith("composite") || name.startsWith("deferred") || name.contains("gbuffers_terrain")) {
            dumpShaderSource(name + "_" + vertResult.source().length() + ".vsh", vertResult.source());
            dumpShaderSource(name + "_" + fragResult.source().length() + ".fsh", fragResult.source());
        }

        try {
            vertexShader = compileShader(GL20.GL_VERTEX_SHADER, vertResult.source(), name + ".vsh");
            fragmentShader = compileShader(GL20.GL_FRAGMENT_SHADER, fragResult.source(), name + ".fsh");

            programId = GL20.glCreateProgram();
            GL20.glAttachShader(programId, vertexShader);
            GL20.glAttachShader(programId, fragmentShader);

            // Bind vertex attributes before linking (overridable by subclasses)
            bindVertexAttributes(programId);

            GL20.glLinkProgram(programId);

            if (GL20.glGetProgrami(programId, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
                String log = GL20.glGetProgramInfoLog(programId);
                LOGGER.error("Shader '{}' link failed: {}", name, log);
                dispose();
                return false;
            }

            lookupUniforms();
            compiled = true;
            LOGGER.debug("Shader pass '{}' compiled (program={})", name, programId);
            return true;

        } catch (RuntimeException e) {
            LOGGER.error("Shader '{}' compilation failed: {}", name, e.getMessage());
            dispose();
            return false;
        }
    }

    /**
     * Bind this shader program.
     */
    public void bind() {
        if (compiled) GL20.glUseProgram(programId);
    }

    /**
     * Unbind (use program 0).
     */
    public void unbind() {
        GL20.glUseProgram(0);
    }

    /**
     * Set common uniforms for the current frame.
     */
    public void setFrameUniforms(float viewWidth, float viewHeight, int frameCounter,
                                 float frameTime, long worldTime,
                                 float rainStrength, float wetness) {
        if (uViewWidth >= 0) GL20.glUniform1f(uViewWidth, viewWidth);
        if (uViewHeight >= 0) GL20.glUniform1f(uViewHeight, viewHeight);
        if (uFrameCounter >= 0) GL20.glUniform1i(uFrameCounter, frameCounter);
        if (uFrameMod8 >= 0) GL20.glUniform1f(uFrameMod8, (float) (frameCounter % 8));
        if (uFrameTime >= 0) GL20.glUniform1f(uFrameTime, frameTime);
        if (uWorldTime >= 0) GL20.glUniform1i(uWorldTime, (int) (worldTime % 24000));
        if (uRainStrength >= 0) GL20.glUniform1f(uRainStrength, rainStrength);
        if (uWetness >= 0) GL20.glUniform1f(uWetness, wetness);
    }

    /**
     * Set camera position uniform.
     */
    public void setCameraPosition(float x, float y, float z) {
        if (uCameraPosition >= 0) GL20.glUniform3f(uCameraPosition, x, y, z);
    }

    /**
     * Set sun/moon position uniforms.
     */
    public void setSunMoonPosition(float sunX, float sunY, float sunZ,
                                   float moonX, float moonY, float moonZ) {
        if (uSunPosition >= 0) GL20.glUniform3f(uSunPosition, sunX, sunY, sunZ);
        if (uMoonPosition >= 0) GL20.glUniform3f(uMoonPosition, moonX, moonY, moonZ);
    }

    /**
     * Set matrix uniforms (both Iris-style and GLSL 130 compatibility names).
     */
    public void setMatrices(float[] modelView, float[] projection, float[] mvp) {
        if (uModelViewMatrix >= 0) GL20.glUniformMatrix4fv(uModelViewMatrix, false, modelView);
        if (uProjectionMatrix >= 0) GL20.glUniformMatrix4fv(uProjectionMatrix, false, projection);
        if (uModelViewProjectionMatrix >= 0) GL20.glUniformMatrix4fv(uModelViewProjectionMatrix, false, mvp);

        // Also set GLSL 130 compatibility uniforms
        if (uCompatModelViewMatrix >= 0) GL20.glUniformMatrix4fv(uCompatModelViewMatrix, false, modelView);
        if (uCompatProjectionMatrix >= 0) GL20.glUniformMatrix4fv(uCompatProjectionMatrix, false, projection);
        if (uCompatModelViewProjectionMatrix >= 0) GL20.glUniformMatrix4fv(uCompatModelViewProjectionMatrix, false, mvp);
    }

    /**
     * Set the normal matrix (GLSL 130 compatibility).
     */
    public void setNormalMatrix(float[] normalMatrix3x3) {
        if (uNormalMatrix >= 0) GL20.glUniformMatrix3fv(uNormalMatrix, false, normalMatrix3x3);
        if (uCompatNormalMatrix >= 0) GL20.glUniformMatrix3fv(uCompatNormalMatrix, false, normalMatrix3x3);
    }

    /**
     * Set the entityColor uniform (hurt flash / overlay color for entities).
     * Components: (r, g, b, a) where a > 0 triggers color mixing in the shader.
     */
    public void setEntityColor(float r, float g, float b, float a) {
        if (uEntityColor >= 0) GL20.glUniform4f(uEntityColor, r, g, b, a);
    }

    /**
     * Set inverse matrix uniforms (gbufferModelViewInverse, gbufferProjectionInverse).
     * Required by Complementary Shaders and most Iris-compatible shader packs.
     */
    public void setInverseMatrices(float[] modelViewInverse, float[] projectionInverse) {
        if (uModelViewMatrixInverse >= 0) GL20.glUniformMatrix4fv(uModelViewMatrixInverse, false, modelViewInverse);
        if (uProjectionMatrixInverse >= 0) GL20.glUniformMatrix4fv(uProjectionMatrixInverse, false, projectionInverse);
    }

    /**
     * Set Iris-style frame-constant matrix uniforms only (gbufferModelView, gbufferProjection, gbufferModelViewProjection).
     * Does NOT touch compat uniforms (mccs_*). Use this for terrain where gbufferModelView = base camera view
     * while mccs_ModelViewMatrix = per-chunk MV.
     */
    public void setIrisMatrices(float[] modelView, float[] projection, float[] mvp) {
        if (uModelViewMatrix >= 0) GL20.glUniformMatrix4fv(uModelViewMatrix, false, modelView);
        if (uProjectionMatrix >= 0) GL20.glUniformMatrix4fv(uProjectionMatrix, false, projection);
        if (uModelViewProjectionMatrix >= 0) GL20.glUniformMatrix4fv(uModelViewProjectionMatrix, false, mvp);
    }

    /**
     * Set per-draw compat matrix uniforms only (mccs_ModelViewMatrix, mccs_ProjectionMatrix, mccs_ModelViewProjectionMatrix).
     * These map to gl_ModelViewMatrix / gl_ProjectionMatrix / gl_ModelViewProjectionMatrix in GLSL 130.
     * Does NOT touch Iris-style uniforms (gbufferModelView etc.).
     */
    public void setCompatMatrices(float[] modelView, float[] projection, float[] mvp) {
        if (uCompatModelViewMatrix >= 0) GL20.glUniformMatrix4fv(uCompatModelViewMatrix, false, modelView);
        if (uCompatProjectionMatrix >= 0) GL20.glUniformMatrix4fv(uCompatProjectionMatrix, false, projection);
        if (uCompatModelViewProjectionMatrix >= 0) GL20.glUniformMatrix4fv(uCompatModelViewProjectionMatrix, false, mvp);
    }

    /**
     * Set lighting and environment uniforms.
     *
     * @param eyeBrightnessX     raw block light at camera (0-240)
     * @param eyeBrightnessY     raw sky light at camera (0-240)
     * @param smoothBrightnessX  smoothed block light (0-240)
     * @param smoothBrightnessY  smoothed sky light (0-240)
     * @param screenBrightness   Options.gamma (0.0-1.0+)
     * @param fogR/fogG/fogB     fog color (0-1)
     * @param fogDensity         fog density
     * @param skyR/skyG/skyB     sky color (0-1)
     * @param nightVision        night vision strength (0-1)
     * @param centerDepthSmooth  depth at screen center (0-1)
     * @param near               near clip plane
     * @param far                far clip plane (render distance)
     * @param isEyeInWater       0=air, 1=water, 2=lava
     * @param heldItemId         held item ID (simplified)
     * @param heldBlockLightValue held item light level (0-15)
     */
    public void setEnvironmentUniforms(int eyeBrightnessX, int eyeBrightnessY,
                                        int smoothBrightnessX, int smoothBrightnessY,
                                        float screenBrightness,
                                        float fogR, float fogG, float fogB,
                                        float fogDensity,
                                        float fogStart, float fogEnd,
                                        float skyR, float skyG, float skyB,
                                        float nightVision, float centerDepthSmooth,
                                        float near, float far,
                                        int isEyeInWater,
                                        int heldItemId, int heldBlockLightValue) {
        if (uEyeBrightness >= 0) GL20.glUniform2i(uEyeBrightness, eyeBrightnessX, eyeBrightnessY);
        if (uEyeBrightnessSmooth >= 0) GL20.glUniform2i(uEyeBrightnessSmooth, smoothBrightnessX, smoothBrightnessY);
        if (uScreenBrightness >= 0) GL20.glUniform1f(uScreenBrightness, screenBrightness);
        if (uFogColor >= 0) GL20.glUniform3f(uFogColor, fogR, fogG, fogB);
        if (uFogDensity >= 0) GL20.glUniform1f(uFogDensity, fogDensity);
        if (uSkyColor >= 0) GL20.glUniform3f(uSkyColor, skyR, skyG, skyB);
        if (uNightVision >= 0) GL20.glUniform1f(uNightVision, nightVision);
        if (uCenterDepthSmooth >= 0) GL20.glUniform1f(uCenterDepthSmooth, centerDepthSmooth);
        if (uNear >= 0) GL20.glUniform1f(uNear, near);
        if (uFar >= 0) GL20.glUniform1f(uFar, far);
        if (uIsEyeInWater >= 0) GL20.glUniform1i(uIsEyeInWater, isEyeInWater);
        if (uHeldItemId >= 0) GL20.glUniform1i(uHeldItemId, heldItemId);
        if (uHeldItemId2 >= 0) GL20.glUniform1i(uHeldItemId2, 0);
        if (uHeldBlockLightValue >= 0) GL20.glUniform1i(uHeldBlockLightValue, heldBlockLightValue);
        if (uHeldBlockLightValue2 >= 0) GL20.glUniform1i(uHeldBlockLightValue2, 0);

        // GLSL 130 gl_Fog compatibility (mccs_Fog struct).
        // Replaces deprecated gl_Fog built-in. Used by gbuffers shaders for fog/underwater effects.
        // fogColor = MC's current fog color (blue-ish underwater, grey in air).
        // fogStart/fogEnd = linear fog boundaries from RenderSystem.
        // fogScale = 1/(fogEnd - fogStart) for linear fog interpolation.
        if (uFogStructColor >= 0) GL20.glUniform4f(uFogStructColor, fogR, fogG, fogB, 1.0f);
        if (uFogStructDensity >= 0) GL20.glUniform1f(uFogStructDensity, fogDensity);
        if (uFogStructStart >= 0) GL20.glUniform1f(uFogStructStart, fogStart);
        if (uFogStructEnd >= 0) GL20.glUniform1f(uFogStructEnd, fogEnd);
        float fogScale = (fogEnd - fogStart) > 0 ? 1.0f / (fogEnd - fogStart) : 0.0f;
        if (uFogStructScale >= 0) GL20.glUniform1f(uFogStructScale, fogScale);
    }

    /**
     * Set additional uniforms required by Complementary Shaders and similar packs.
     *
     * @param sunAngle      celestial angle (0.0-1.0, where 0 = sunrise, 0.25 = noon, 0.5 = sunset, 0.75 = midnight)
     * @param aspectRatio   viewWidth / viewHeight
     * @param eyeAltitude   camera Y position in world coordinates
     * @param worldDay      world day count (dayTime / 24000)
     * @param moonPhase     moon phase (0-7)
     * @param rainStrengthS smoothed rain strength (0.0-1.0)
     * @param isDry         1.0 - rainStrength (approx)
     * @param isRainy       rainStrength (approx)
     * @param isSnowy       0.0 (no snow detection yet)
     * @param isEyeInCave   0.0 = outdoors, 1.0 = cave (estimated from sky light)
     * @param blindFactor   blindness effect strength (0.0-1.0)
     * @param darknessFactor darkness effect strength (0.0-1.0)
     */
    public void setAdditionalUniforms(float sunAngle, float aspectRatio, float eyeAltitude,
                                       int worldDay, int moonPhase,
                                       float rainStrengthS, float isDry, float isRainy, float isSnowy,
                                       float isEyeInCave, float blindFactor, float darknessFactor) {
        if (uSunAngle >= 0) GL20.glUniform1f(uSunAngle, sunAngle);
        if (uAspectRatio >= 0) GL20.glUniform1f(uAspectRatio, aspectRatio);
        if (uEyeAltitude >= 0) GL20.glUniform1f(uEyeAltitude, eyeAltitude);
        if (uWorldDay >= 0) GL20.glUniform1i(uWorldDay, worldDay);
        if (uMoonPhase >= 0) GL20.glUniform1i(uMoonPhase, moonPhase);
        if (uRainStrengthS >= 0) GL20.glUniform1f(uRainStrengthS, rainStrengthS);
        if (uIsDry >= 0) GL20.glUniform1f(uIsDry, isDry);
        if (uIsRainy >= 0) GL20.glUniform1f(uIsRainy, isRainy);
        if (uIsSnowy >= 0) GL20.glUniform1f(uIsSnowy, isSnowy);
        if (uIsEyeInCave >= 0) GL20.glUniform1f(uIsEyeInCave, isEyeInCave);
        if (uBlindFactor >= 0) GL20.glUniform1f(uBlindFactor, blindFactor);
        if (uDarknessFactor >= 0) GL20.glUniform1f(uDarknessFactor, darknessFactor);
    }

    /**
     * Set shadow matrix uniforms.
     */
    public void setShadowMatrices(float[] shadowModelView, float[] shadowProjection) {
        if (uShadowModelView >= 0) GL20.glUniformMatrix4fv(uShadowModelView, false, shadowModelView);
        if (uShadowProjection >= 0) GL20.glUniformMatrix4fv(uShadowProjection, false, shadowProjection);
    }

    /**
     * Set shadow inverse matrix uniforms.
     * Required by shadow.vsh: position = shadowModelViewInverse * shadowProjectionInverse * ftransform()
     */
    public void setShadowInverseMatrices(float[] shadowModelViewInverse, float[] shadowProjectionInverse) {
        if (uShadowModelViewInverse >= 0) GL20.glUniformMatrix4fv(uShadowModelViewInverse, false, shadowModelViewInverse);
        if (uShadowProjectionInverse >= 0) GL20.glUniformMatrix4fv(uShadowProjectionInverse, false, shadowProjectionInverse);
    }

    /**
     * Set the texture matrix (GLSL 130 compatibility).
     */
    public void setTextureMatrix(int index, float[] matrix) {
        if (index == 0 && uCompatTextureMatrix >= 0) {
            GL20.glUniformMatrix4fv(uCompatTextureMatrix, false, matrix);
        } else if (index == 1 && uCompatTextureMatrix1 >= 0) {
            GL20.glUniformMatrix4fv(uCompatTextureMatrix1, false, matrix);
        }
    }

    /**
     * Bind texture samplers to their expected units.
     */
    public void bindSamplerUnits() {
        if (uTexture >= 0) GL20.glUniform1i(uTexture, 0);
        if (uLightmap >= 0) GL20.glUniform1i(uLightmap, 1);
        if (uNormals >= 0) GL20.glUniform1i(uNormals, 2);
        if (uSpecular >= 0) GL20.glUniform1i(uSpecular, 3);
        for (int i = 0; i < 16; i++) {
            if (uColortex[i] >= 0) GL20.glUniform1i(uColortex[i], 4 + i);
        }
        for (int i = 0; i < 3; i++) {
            if (uDepthtex[i] >= 0) GL20.glUniform1i(uDepthtex[i], 20 + i);
        }
        for (int i = 0; i < 2; i++) {
            if (uShadowtex[i] >= 0) GL20.glUniform1i(uShadowtex[i], 23 + i);
            if (uShadowcolor[i] >= 0) GL20.glUniform1i(uShadowcolor[i], 25 + i);
        }
        if (uNoisetex >= 0) GL20.glUniform1i(uNoisetex, 27);
    }

    /**
     * Dispose GL resources.
     */
    public void dispose() {
        if (vertexShader != 0) { GL20.glDeleteShader(vertexShader); vertexShader = 0; }
        if (fragmentShader != 0) { GL20.glDeleteShader(fragmentShader); fragmentShader = 0; }
        if (programId != 0) { GL20.glDeleteProgram(programId); programId = 0; }
        compiled = false;
    }

    private void lookupUniforms() {
        uModelViewMatrix = loc("gbufferModelView");
        uProjectionMatrix = loc("gbufferProjection");
        uModelViewProjectionMatrix = loc("gbufferModelViewProjection");
        uNormalMatrix = loc("gbufferNormalMatrix");
        uModelViewMatrixInverse = loc("gbufferModelViewInverse");
        uProjectionMatrixInverse = loc("gbufferProjectionInverse");
        uCameraPosition = loc("cameraPosition");
        uSunPosition = loc("sunPosition");
        uMoonPosition = loc("moonPosition");
        uShadowModelView = loc("shadowModelView");
        uShadowProjection = loc("shadowProjection");
        uShadowModelViewInverse = loc("shadowModelViewInverse");
        uShadowProjectionInverse = loc("shadowProjectionInverse");
        uViewWidth = loc("viewWidth");
        uViewHeight = loc("viewHeight");
        uFrameCounter = loc("frameCounter");
        uFrameTime = loc("frameTimeCounter");
        uFrameMod8 = loc("framemod8");
        uWorldTime = loc("worldTime");
        uRainStrength = loc("rainStrength");
        uWetness = loc("wetness");

        uEyeBrightness = loc("eyeBrightness");
        uEyeBrightnessSmooth = loc("eyeBrightnessSmooth");
        uScreenBrightness = loc("screenBrightness");
        uFogColor = loc("fogColor");
        uFogDensity = loc("fogDensity");
        uSkyColor = loc("skyColor");
        uNightVision = loc("nightVision");
        uCenterDepthSmooth = loc("centerDepthSmooth");
        uNear = loc("near");
        uFar = loc("far");
        uIsEyeInWater = loc("isEyeInWater");
        uHeldItemId = loc("heldItemId");
        uHeldItemId2 = loc("heldItemId2");
        uHeldBlockLightValue = loc("heldBlockLightValue");
        uHeldBlockLightValue2 = loc("heldBlockLightValue2");

        // Additional uniforms required by Complementary Shaders
        uSunAngle = loc("sunAngle");
        uAspectRatio = loc("aspectRatio");
        uEyeAltitude = loc("eyeAltitude");
        uWorldDay = loc("worldDay");
        uMoonPhase = loc("moonPhase");
        uRainStrengthS = loc("rainStrengthS");
        uIsDry = loc("isDry");
        uIsRainy = loc("isRainy");
        uIsSnowy = loc("isSnowy");
        uIsEyeInCave = loc("isEyeInCave");
        uBlindFactor = loc("blindFactor");
        uDarknessFactor = loc("darknessFactor");
        uNoisetex = loc("noisetex");

        uEntityColor = loc("entityColor");

        uTexture = loc("gtexture");  // renamed from 'texture' to avoid GLSL 410 conflict
        if (uTexture < 0) uTexture = loc("texture");
        if (uTexture < 0) uTexture = loc("tex");
        uLightmap = loc("lightmap");
        uNormals = loc("normals");
        uSpecular = loc("specular");

        for (int i = 0; i < 16; i++) uColortex[i] = loc("colortex" + i);
        for (int i = 0; i < 3; i++) uDepthtex[i] = loc("depthtex" + i);
        for (int i = 0; i < 2; i++) uShadowtex[i] = loc("shadowtex" + i);
        for (int i = 0; i < 2; i++) uShadowcolor[i] = loc("shadowcolor" + i);

        // GLSL 130 gl_Fog compatibility (mccs_Fog struct members)
        uFogStructColor = loc("mccs_Fog.color");
        uFogStructDensity = loc("mccs_Fog.density");
        uFogStructStart = loc("mccs_Fog.start");
        uFogStructEnd = loc("mccs_Fog.end");
        uFogStructScale = loc("mccs_Fog.scale");

        // GLSL 130 compatibility uniforms (injected by GlslPatcher)
        uCompatModelViewMatrix = loc("mccs_ModelViewMatrix");
        uCompatProjectionMatrix = loc("mccs_ProjectionMatrix");
        uCompatModelViewProjectionMatrix = loc("mccs_ModelViewProjectionMatrix");
        uCompatNormalMatrix = loc("mccs_NormalMatrix");
        uCompatTextureMatrix = loc("mccs_TextureMatrix[0]");
        uCompatTextureMatrix1 = loc("mccs_TextureMatrix[1]");
    }

    private int loc(String name) {
        return GL20.glGetUniformLocation(programId, name);
    }

    private static int compileShader(int type, String source, String fileName) {
        int shader = GL20.glCreateShader(type);
        GL20.glShaderSource(shader, source);
        GL20.glCompileShader(shader);

        if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            String log = GL20.glGetShaderInfoLog(shader);
            GL20.glDeleteShader(shader);
            throw new RuntimeException(fileName + ": " + log);
        }
        return shader;
    }

    /**
     * Bind vertex attributes before linking. Override in subclasses to use
     * different attribute locations (e.g., MC-compatible locations for gbuffers).
     */
    protected void bindVertexAttributes(int programId) {
        // GLSL 130 compatibility vertex attributes (default for composite/deferred/final)
        GL20.glBindAttribLocation(programId, 0, "mccs_Vertex");
        GL20.glBindAttribLocation(programId, 2, "mccs_Normal");
        GL20.glBindAttribLocation(programId, 3, "mccs_Color");
        GL20.glBindAttribLocation(programId, 8, "mccs_MultiTexCoord0");
        GL20.glBindAttribLocation(programId, 9, "mccs_MultiTexCoord1");

        // Standard Iris/OptiFine attribute names
        GL20.glBindAttribLocation(programId, 11, "mc_Entity");
        GL20.glBindAttribLocation(programId, 12, "mc_midTexCoord");
        GL20.glBindAttribLocation(programId, 13, "at_tangent");
    }

    /**
     * Dump shader source to file for debugging.
     */
    private static void dumpShaderSource(String fileName, String source) {
        try {
            java.nio.file.Path dumpDir = java.nio.file.Path.of("shader_dumps");
            java.nio.file.Files.createDirectories(dumpDir);
            java.nio.file.Path dumpFile = dumpDir.resolve(fileName.replace('/', '_'));
            java.nio.file.Files.writeString(dumpFile, source);
            LOGGER.info("[MCCS] Dumped shader source: {} ({} chars)", dumpFile, source.length());
        } catch (java.io.IOException e) {
            LOGGER.error("[MCCS] Failed to dump shader: {}", fileName, e);
        }
    }

    // Getters
    public String getName() { return name; }
    public int getProgramId() { return programId; }
    public boolean isCompiled() { return compiled; }
}
