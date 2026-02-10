package com.imperialarchitects.mccreateshader.shader.pipeline;

import com.imperialarchitects.mccreateshader.shader.glsl.GlslPatcher;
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

    // GLSL 130 compatibility uniform locations (mccs_ prefixed)
    protected int uCompatModelViewMatrix = -1;
    protected int uCompatProjectionMatrix = -1;
    protected int uCompatModelViewProjectionMatrix = -1;
    protected int uCompatNormalMatrix = -1;
    protected int uCompatTextureMatrix = -1;
    protected int uCameraPosition = -1;
    protected int uSunPosition = -1;
    protected int uMoonPosition = -1;
    protected int uShadowModelView = -1;
    protected int uShadowProjection = -1;
    protected int uViewWidth = -1;
    protected int uViewHeight = -1;
    protected int uFrameCounter = -1;
    protected int uFrameTime = -1;
    protected int uWorldTime = -1;
    protected int uRainStrength = -1;
    protected int uWetness = -1;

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
     * Set shadow matrix uniforms.
     */
    public void setShadowMatrices(float[] shadowModelView, float[] shadowProjection) {
        if (uShadowModelView >= 0) GL20.glUniformMatrix4fv(uShadowModelView, false, shadowModelView);
        if (uShadowProjection >= 0) GL20.glUniformMatrix4fv(uShadowProjection, false, shadowProjection);
    }

    /**
     * Set the texture matrix (GLSL 130 compatibility).
     */
    public void setTextureMatrix(int index, float[] matrix) {
        if (uCompatTextureMatrix >= 0 && index == 0) {
            GL20.glUniformMatrix4fv(uCompatTextureMatrix, false, matrix);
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
        uCameraPosition = loc("cameraPosition");
        uSunPosition = loc("sunPosition");
        uMoonPosition = loc("moonPosition");
        uShadowModelView = loc("shadowModelView");
        uShadowProjection = loc("shadowProjection");
        uViewWidth = loc("viewWidth");
        uViewHeight = loc("viewHeight");
        uFrameCounter = loc("frameCounter");
        uFrameTime = loc("frameTimeCounter");
        uWorldTime = loc("worldTime");
        uRainStrength = loc("rainStrength");
        uWetness = loc("wetness");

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

        // GLSL 130 compatibility uniforms (injected by GlslPatcher)
        uCompatModelViewMatrix = loc("mccs_ModelViewMatrix");
        uCompatProjectionMatrix = loc("mccs_ProjectionMatrix");
        uCompatModelViewProjectionMatrix = loc("mccs_ModelViewProjectionMatrix");
        uCompatNormalMatrix = loc("mccs_NormalMatrix");
        uCompatTextureMatrix = loc("mccs_TextureMatrix[0]");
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

    // Getters
    public String getName() { return name; }
    public int getProgramId() { return programId; }
    public boolean isCompiled() { return compiled; }
}
