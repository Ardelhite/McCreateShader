package com.imperialarchitects.mccreateshader.shader.framebuffer;

import com.mojang.logging.LogUtils;
import org.lwjgl.opengl.*;
import org.slf4j.Logger;

/**
 * Manages Framebuffer Objects (FBOs) for the shader pipeline.
 * Provides the standard set of render targets used by shader packs:
 *
 * Color targets (colortex0 through colortex15):
 *   colortex0 - Main color (albedo)
 *   colortex1 - Normal map
 *   colortex2 - Specular/PBR data
 *   colortex3-15 - User-defined (shader pack dependent)
 *
 * Depth targets:
 *   depthtex0 - Scene depth (with translucents)
 *   depthtex1 - Scene depth (opaque only)
 *   depthtex2 - Scene depth (hand excluded)
 *
 * Shadow targets:
 *   shadowtex0 - Shadow depth (all geometry)
 *   shadowtex1 - Shadow depth (opaque only)
 *   shadowcolor0 - Shadow color
 *   shadowcolor1 - Shadow color secondary
 */
public final class FramebufferManager {

    private static final Logger LOGGER = LogUtils.getLogger();

    public static final int MAX_COLOR_TEXTURES = 16;
    public static final int MAX_DEPTH_TEXTURES = 3;

    /** Main scene FBO. */
    private int sceneFbo;

    /** Shadow map FBO. */
    private int shadowFbo;

    /** Composite pass FBO (ping-pong). */
    private int compositeFboA;
    private int compositeFboB;

    /** Composite pass color textures (ping-pong output). */
    private int compositeTexA, compositeTexB;

    /** Color textures (colortex0-15). */
    private final int[] colorTextures = new int[MAX_COLOR_TEXTURES];

    /** Depth textures (depthtex0-2). */
    private final int[] depthTextures = new int[MAX_DEPTH_TEXTURES];

    /** Shadow textures. */
    private int shadowTex0, shadowTex1;
    private int shadowColor0, shadowColor1;

    /** Dimensions. */
    private int sceneWidth, sceneHeight;
    private int shadowMapSize;

    /** Active color attachment count for the current program. */
    private int activeColorAttachments = 1;

    private boolean initialized = false;

    /**
     * Initialize framebuffers with the given dimensions.
     * Must be called on the render thread.
     *
     * @param width       scene framebuffer width
     * @param height      scene framebuffer height
     * @param shadowSize  shadow map resolution
     */
    public void initialize(int width, int height, int shadowSize) {
        if (initialized) dispose();

        this.sceneWidth = width;
        this.sceneHeight = height;
        this.shadowMapSize = shadowSize;

        createSceneFramebuffer();
        createShadowFramebuffer();
        createCompositeFramebuffers();

        initialized = true;
        LOGGER.info("FramebufferManager initialized: scene={}x{}, shadow={}x{}",
                width, height, shadowSize, shadowSize);
    }

    /**
     * Resize the scene framebuffers.
     */
    public void resize(int width, int height) {
        if (width == sceneWidth && height == sceneHeight) return;

        LOGGER.debug("Resizing framebuffers: {}x{} → {}x{}", sceneWidth, sceneHeight, width, height);
        sceneWidth = width;
        sceneHeight = height;

        // Recreate scene textures at new size
        deleteSceneTextures();
        createSceneTextures();
        attachSceneTextures();

        deleteCompositeTextures();
        createCompositeFramebuffers();
    }

    /**
     * Bind the scene FBO for gbuffer rendering.
     */
    public void bindSceneFbo() {
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, sceneFbo);
        GL11.glViewport(0, 0, sceneWidth, sceneHeight);
    }

    /**
     * Bind the shadow FBO for shadow pass rendering.
     */
    public void bindShadowFbo() {
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, shadowFbo);
        GL11.glViewport(0, 0, shadowMapSize, shadowMapSize);
    }

    /**
     * Bind composite FBO (A or B for ping-pong).
     */
    public void bindCompositeFbo(boolean useB) {
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, useB ? compositeFboB : compositeFboA);
        GL11.glViewport(0, 0, sceneWidth, sceneHeight);
    }

    /**
     * Bind the default framebuffer (screen).
     */
    public void bindDefaultFbo() {
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
    }

    /**
     * Set the number of active draw buffers for the current program.
     */
    public void setDrawBuffers(int count) {
        activeColorAttachments = Math.min(count, MAX_COLOR_TEXTURES);
        int[] buffers = new int[activeColorAttachments];
        for (int i = 0; i < activeColorAttachments; i++) {
            buffers[i] = GL30.GL_COLOR_ATTACHMENT0 + i;
        }
        GL20.glDrawBuffers(buffers);
    }

    /**
     * Bind a color texture for reading in a shader.
     */
    public void bindColorTexture(int index, int textureUnit) {
        if (index >= 0 && index < MAX_COLOR_TEXTURES && colorTextures[index] != 0) {
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + textureUnit);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, colorTextures[index]);
        }
    }

    /**
     * Bind a depth texture for reading in a shader.
     */
    public void bindDepthTexture(int index, int textureUnit) {
        if (index >= 0 && index < MAX_DEPTH_TEXTURES && depthTextures[index] != 0) {
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + textureUnit);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, depthTextures[index]);
        }
    }

    /**
     * Bind shadow textures for reading.
     */
    public void bindShadowTexture(int index, int textureUnit) {
        GL13.glActiveTexture(GL13.GL_TEXTURE0 + textureUnit);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, index == 0 ? shadowTex0 : shadowTex1);
    }

    /**
     * Bind a composite pass output texture for reading.
     */
    public void bindCompositeTexture(boolean useB, int textureUnit) {
        GL13.glActiveTexture(GL13.GL_TEXTURE0 + textureUnit);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, useB ? compositeTexB : compositeTexA);
    }

    /**
     * Bind shadow color texture for reading.
     */
    public void bindShadowColor(int index, int textureUnit) {
        GL13.glActiveTexture(GL13.GL_TEXTURE0 + textureUnit);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, index == 0 ? shadowColor0 : shadowColor1);
    }

    /**
     * Clear all color and depth attachments of the scene FBO.
     */
    public void clearSceneFbo() {
        bindSceneFbo();
        GL11.glClearColor(0, 0, 0, 0);
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
    }

    /**
     * Clear the shadow FBO.
     */
    public void clearShadowFbo() {
        bindShadowFbo();
        GL11.glClear(GL11.GL_DEPTH_BUFFER_BIT | GL11.GL_COLOR_BUFFER_BIT);
    }

    /**
     * Initialize G-buffer textures (colortex2-3) with sensible defaults.
     * Called before pipeline execution when gbuffers are not yet integrated.
     *
     * NOTE: colortex1 is NOT cleared here — it receives the blitted vanilla scene
     * because Complementary's final.fsh reads colortex1 (composite chain output).
     *
     * colortex2 = (0.0, 0.0, 0.0, 1.0) — no specular
     * colortex3 = (0.0, 0.0, 0.0, 0.0) — empty
     */
    public void initializeGbufferDefaults() {
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, sceneFbo);
        // Enable draw to attachments 2-3 so glClearBufferfv can target them
        GL20.glDrawBuffers(new int[]{
                GL30.GL_COLOR_ATTACHMENT0, GL30.GL_NONE,
                GL30.GL_COLOR_ATTACHMENT2, GL30.GL_COLOR_ATTACHMENT3
        });
        GL30.glClearBufferfv(GL11.GL_COLOR, 2, new float[]{0.0f, 0.0f, 0.0f, 1.0f});
        GL30.glClearBufferfv(GL11.GL_COLOR, 3, new float[]{0.0f, 0.0f, 0.0f, 0.0f});

        // Restore standard draw buffers for subsequent rendering
        GL20.glDrawBuffers(new int[]{
                GL30.GL_COLOR_ATTACHMENT0, GL30.GL_COLOR_ATTACHMENT1,
                GL30.GL_COLOR_ATTACHMENT2, GL30.GL_COLOR_ATTACHMENT3
        });
    }

    // ===== Creation methods =====

    private void createSceneFramebuffer() {
        sceneFbo = GL30.glGenFramebuffers();
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, sceneFbo);

        createSceneTextures();
        attachSceneTextures();

        checkFramebufferComplete("scene");
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
    }

    private void createSceneTextures() {
        // Create color textures (colortex0-3 by default, others on demand)
        for (int i = 0; i < 4; i++) {
            colorTextures[i] = createColorTexture(sceneWidth, sceneHeight);
        }

        // Create depth textures matching Minecraft's mainRenderTarget format exactly:
        // GL_DEPTH_COMPONENT (unsized) + GL_FLOAT → resolves to DEPTH_COMPONENT32F on macOS
        for (int i = 0; i < MAX_DEPTH_TEXTURES; i++) {
            depthTextures[i] = createSceneDepthTexture(sceneWidth, sceneHeight);
        }
    }

    private void attachSceneTextures() {
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, sceneFbo);

        for (int i = 0; i < 4; i++) {
            GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER,
                    GL30.GL_COLOR_ATTACHMENT0 + i, GL11.GL_TEXTURE_2D, colorTextures[i], 0);
        }
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER,
                GL30.GL_DEPTH_ATTACHMENT, GL11.GL_TEXTURE_2D, depthTextures[0], 0);
    }

    private void createShadowFramebuffer() {
        shadowFbo = GL30.glGenFramebuffers();
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, shadowFbo);

        shadowTex0 = createShadowDepthTexture(shadowMapSize, shadowMapSize);
        shadowTex1 = createShadowDepthTexture(shadowMapSize, shadowMapSize);
        shadowColor0 = createColorTexture(shadowMapSize, shadowMapSize);
        shadowColor1 = createColorTexture(shadowMapSize, shadowMapSize);

        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER,
                GL30.GL_DEPTH_ATTACHMENT, GL11.GL_TEXTURE_2D, shadowTex0, 0);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER,
                GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, shadowColor0, 0);

        checkFramebufferComplete("shadow");
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
    }

    private void createCompositeFramebuffers() {
        compositeTexA = createColorTexture(sceneWidth, sceneHeight);
        compositeTexB = createColorTexture(sceneWidth, sceneHeight);

        compositeFboA = GL30.glGenFramebuffers();
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, compositeFboA);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER,
                GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, compositeTexA, 0);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER,
                GL30.GL_DEPTH_ATTACHMENT, GL11.GL_TEXTURE_2D, depthTextures[0], 0);
        checkFramebufferComplete("compositeA");

        compositeFboB = GL30.glGenFramebuffers();
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, compositeFboB);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER,
                GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, compositeTexB, 0);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER,
                GL30.GL_DEPTH_ATTACHMENT, GL11.GL_TEXTURE_2D, depthTextures[0], 0);
        checkFramebufferComplete("compositeB");

        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
    }

    private int createColorTexture(int width, int height) {
        int tex = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL30.GL_RGBA16F,
                width, height, 0, GL11.GL_RGBA, GL11.GL_FLOAT, (java.nio.ByteBuffer) null);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL13.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL13.GL_CLAMP_TO_EDGE);
        return tex;
    }

    /**
     * Create a depth texture matching Minecraft's mainRenderTarget format exactly.
     * MC uses: glTexImage2D(GL_TEXTURE_2D, 0, GL_DEPTH_COMPONENT, w, h, 0, GL_DEPTH_COMPONENT, GL_FLOAT, null)
     * This resolves to GL_DEPTH_COMPONENT32F on macOS Metal backend,
     * ensuring glBlitFramebuffer format compatibility.
     */
    private int createSceneDepthTexture(int width, int height) {
        int tex = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_DEPTH_COMPONENT,
                width, height, 0, GL11.GL_DEPTH_COMPONENT, GL11.GL_FLOAT, (java.nio.ByteBuffer) null);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL13.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL13.GL_CLAMP_TO_EDGE);
        return tex;
    }

    /**
     * Create a depth-only texture (GL_DEPTH_COMPONENT24) for shadow FBOs.
     */
    private int createShadowDepthTexture(int width, int height) {
        int tex = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL14.GL_DEPTH_COMPONENT24,
                width, height, 0, GL11.GL_DEPTH_COMPONENT, GL11.GL_UNSIGNED_INT, (java.nio.ByteBuffer) null);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL13.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL13.GL_CLAMP_TO_EDGE);
        return tex;
    }

    private void checkFramebufferComplete(String name) {
        int status = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
        if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
            LOGGER.error("Framebuffer '{}' is not complete: status=0x{}", name, Integer.toHexString(status));
        }
    }

    // ===== Cleanup methods =====

    private void deleteSceneTextures() {
        for (int i = 0; i < MAX_COLOR_TEXTURES; i++) {
            if (colorTextures[i] != 0) {
                GL11.glDeleteTextures(colorTextures[i]);
                colorTextures[i] = 0;
            }
        }
        for (int i = 0; i < MAX_DEPTH_TEXTURES; i++) {
            if (depthTextures[i] != 0) {
                GL11.glDeleteTextures(depthTextures[i]);
                depthTextures[i] = 0;
            }
        }
    }

    private void deleteCompositeTextures() {
        if (compositeTexA != 0) { GL11.glDeleteTextures(compositeTexA); compositeTexA = 0; }
        if (compositeTexB != 0) { GL11.glDeleteTextures(compositeTexB); compositeTexB = 0; }
        if (compositeFboA != 0) { GL30.glDeleteFramebuffers(compositeFboA); compositeFboA = 0; }
        if (compositeFboB != 0) { GL30.glDeleteFramebuffers(compositeFboB); compositeFboB = 0; }
    }

    /**
     * Dispose all GL resources.
     */
    public void dispose() {
        if (!initialized) return;

        deleteSceneTextures();
        deleteCompositeTextures();

        if (sceneFbo != 0) { GL30.glDeleteFramebuffers(sceneFbo); sceneFbo = 0; }
        if (shadowFbo != 0) { GL30.glDeleteFramebuffers(shadowFbo); shadowFbo = 0; }

        if (shadowTex0 != 0) { GL11.glDeleteTextures(shadowTex0); shadowTex0 = 0; }
        if (shadowTex1 != 0) { GL11.glDeleteTextures(shadowTex1); shadowTex1 = 0; }
        if (shadowColor0 != 0) { GL11.glDeleteTextures(shadowColor0); shadowColor0 = 0; }
        if (shadowColor1 != 0) { GL11.glDeleteTextures(shadowColor1); shadowColor1 = 0; }

        initialized = false;
        LOGGER.debug("FramebufferManager disposed");
    }

    // Getters
    public int getSceneFbo() { return sceneFbo; }
    public int getShadowFbo() { return shadowFbo; }
    public int getSceneWidth() { return sceneWidth; }
    public int getSceneHeight() { return sceneHeight; }
    public int getShadowMapSize() { return shadowMapSize; }
    public int getColorTexture(int index) { return colorTextures[index]; }
    public int getDepthTexture(int index) { return depthTextures[index]; }
    public int getShadowTex0() { return shadowTex0; }
    public int getShadowTex1() { return shadowTex1; }
    public boolean isInitialized() { return initialized; }
}
