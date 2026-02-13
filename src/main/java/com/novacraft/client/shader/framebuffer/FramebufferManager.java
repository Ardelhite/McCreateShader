package com.novacraft.client.shader.framebuffer;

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

    /** Single composite FBO — textures are dynamically attached per-pass via the flip system. */
    private int compositeFbo;

    /**
     * Number of colortex supported by the composite flip system.
     * GL 4.1 on macOS supports up to 8 color attachments.
     * Complementary Shaders use colortex4-5 in deferred passes.
     */
    private static final int COMPOSITE_COLOR_ATTACHMENTS = 8;

    /**
     * Alternate color textures for the composite flip system.
     * Each colortex 0-7 has two backing textures: the scene texture (colorTextures[i])
     * and an alt texture (altColorTextures[i]). Before each composite pass, the
     * "writable" texture is attached to the FBO while the "readable" is bound as a sampler,
     * preventing read-write feedback loops.
     */
    private final int[] altColorTextures = new int[COMPOSITE_COLOR_ATTACHMENTS];

    /** Current "readable" textures for colortex0-7 during composite passes. */
    private final int[] compositeReadTex = new int[COMPOSITE_COLOR_ATTACHMENTS];

    /** Current "writable" textures for colortex0-7 during composite passes. */
    private final int[] compositeWriteTex = new int[COMPOSITE_COLOR_ATTACHMENTS];

    /** Color textures (colortex0-15). */
    private final int[] colorTextures = new int[MAX_COLOR_TEXTURES];

    /** Depth textures (depthtex0-2). */
    private final int[] depthTextures = new int[MAX_DEPTH_TEXTURES];

    /** Shadow textures. */
    private int shadowTex0, shadowTex1;
    private int shadowColor0, shadowColor1;

    /** Noise texture (256x256 RGB random noise, shared by all passes). */
    private int noiseTexture;

    /** Dummy 1x1 normal map texture: flat surface normal (0.5, 0.5, 1.0) in tangent space. */
    private int dummyNormalTexture;

    /** Dummy 1x1 specular texture: no specularity (0, 0, 0, 0). */
    private int dummySpecularTexture;

    /** Dimensions. */
    private int sceneWidth, sceneHeight;
    private int shadowMapSize;

    /** Active color attachment count for the current program. */
    private int activeColorAttachments = 1;

    private boolean initialized = false;

    /** Per-colortex GL format specification. */
    private static class TexFormat {
        final int internalFormat;
        final int pixelFormat;
        final int pixelType;
        TexFormat(int internalFormat, int pixelFormat, int pixelType) {
            this.internalFormat = internalFormat;
            this.pixelFormat = pixelFormat;
            this.pixelType = pixelType;
        }
    }

    /** Default format for unspecified colortex (Iris/OptiFine default: RGBA8, clamps to [0,1]). */
    private static final TexFormat DEFAULT_COLORTEX_FORMAT =
            new TexFormat(GL11.GL_RGBA8, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE);

    /** Format name → GL format mapping for shader pack colortexNFormat declarations. */
    private static final java.util.Map<String, TexFormat> FORMAT_MAP = new java.util.HashMap<>();
    static {
        // 32-bit float (HDR, unclamped)
        FORMAT_MAP.put("RGBA32F", new TexFormat(GL30.GL_RGBA32F, GL11.GL_RGBA, GL11.GL_FLOAT));
        FORMAT_MAP.put("RGB32F",  new TexFormat(GL30.GL_RGB32F,  GL11.GL_RGB,  GL11.GL_FLOAT));
        FORMAT_MAP.put("RG32F",   new TexFormat(GL30.GL_RG32F,   GL30.GL_RG,   GL11.GL_FLOAT));
        FORMAT_MAP.put("R32F",    new TexFormat(GL30.GL_R32F,    GL11.GL_RED,  GL11.GL_FLOAT));
        // 16-bit float (HDR, unclamped)
        FORMAT_MAP.put("RGBA16F", new TexFormat(GL30.GL_RGBA16F, GL11.GL_RGBA, GL11.GL_FLOAT));
        FORMAT_MAP.put("RGB16F",  new TexFormat(GL30.GL_RGB16F,  GL11.GL_RGB,  GL11.GL_FLOAT));
        FORMAT_MAP.put("RG16F",   new TexFormat(GL30.GL_RG16F,   GL30.GL_RG,   GL11.GL_FLOAT));
        FORMAT_MAP.put("R16F",    new TexFormat(GL30.GL_R16F,    GL11.GL_RED,  GL11.GL_FLOAT));
        // 16-bit normalized (clamps to [0,1] with high precision)
        FORMAT_MAP.put("RGBA16",  new TexFormat(GL11.GL_RGBA16,  GL11.GL_RGBA, GL11.GL_UNSIGNED_SHORT));
        FORMAT_MAP.put("RGB16",   new TexFormat(GL11.GL_RGB16,   GL11.GL_RGB,  GL11.GL_UNSIGNED_SHORT));
        FORMAT_MAP.put("RG16",    new TexFormat(GL30.GL_RG16,    GL30.GL_RG,   GL11.GL_UNSIGNED_SHORT));
        FORMAT_MAP.put("R16",     new TexFormat(GL30.GL_R16,     GL11.GL_RED,  GL11.GL_UNSIGNED_SHORT));
        // 8-bit normalized (clamps to [0,1])
        FORMAT_MAP.put("RGBA8",   new TexFormat(GL11.GL_RGBA8,   GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE));
        FORMAT_MAP.put("RGB8",    new TexFormat(GL11.GL_RGB8,    GL11.GL_RGB,  GL11.GL_UNSIGNED_BYTE));
        FORMAT_MAP.put("RG8",     new TexFormat(GL30.GL_RG8,     GL30.GL_RG,   GL11.GL_UNSIGNED_BYTE));
        FORMAT_MAP.put("R8",      new TexFormat(GL30.GL_R8,      GL11.GL_RED,  GL11.GL_UNSIGNED_BYTE));
        // Packed float (HDR, unclamped, compact)
        FORMAT_MAP.put("R11F_G11F_B10F", new TexFormat(GL30.GL_R11F_G11F_B10F, GL11.GL_RGB, GL11.GL_FLOAT));
    }

    /** Per-colortex format override (index 0-7). null = use DEFAULT_COLORTEX_FORMAT. */
    private final TexFormat[] colorFormats = new TexFormat[COMPOSITE_COLOR_ATTACHMENTS];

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

        // Reset per-colortex formats (will be set after shader pack format parsing)
        for (int i = 0; i < colorFormats.length; i++) colorFormats[i] = null;

        createSceneFramebuffer();
        createShadowFramebuffer();
        createCompositeFramebuffers();
        createNoiseTexture();
        createDummyTextures();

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
     * Reset composite flip state at the start of each frame.
     * Readable textures start as scene textures (gbuffer output),
     * writable textures start as the alternate set.
     */
    public void resetCompositeState() {
        for (int i = 0; i < COMPOSITE_COLOR_ATTACHMENTS; i++) {
            compositeReadTex[i] = colorTextures[i];
            compositeWriteTex[i] = altColorTextures[i];
        }
    }

    /**
     * Configure the composite FBO for a specific pass based on its DRAWBUFFERS directive.
     * Attaches the writable textures and sets glDrawBuffers accordingly.
     *
     * @param drawBufferIndices colortex indices this pass writes to (e.g., {1} for DRAWBUFFERS:1)
     */
    public void setupCompositePass(int[] drawBufferIndices) {
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, compositeFbo);
        GL11.glViewport(0, 0, sceneWidth, sceneHeight);

        // Attach writable textures for all composite colortex slots.
        // Only the slots listed in glDrawBuffers will actually be written.
        for (int i = 0; i < COMPOSITE_COLOR_ATTACHMENTS; i++) {
            GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER,
                    GL30.GL_COLOR_ATTACHMENT0 + i, GL11.GL_TEXTURE_2D, compositeWriteTex[i], 0);
        }

        // Set draw buffers for the indices this pass writes to
        int[] buffers = new int[drawBufferIndices.length];
        for (int i = 0; i < drawBufferIndices.length; i++) {
            int idx = drawBufferIndices[i];
            buffers[i] = (idx >= 0 && idx < COMPOSITE_COLOR_ATTACHMENTS)
                    ? GL30.GL_COLOR_ATTACHMENT0 + idx
                    : GL11.GL_NONE;
        }
        GL20.glDrawBuffers(buffers);
    }

    /**
     * Flip the readable/writable textures for the colortex indices that were just written.
     * After flipping, what was "writable" becomes "readable" for subsequent passes.
     *
     * @param writtenIndices colortex indices that were written by the pass
     */
    public void flipCompositeTextures(int[] writtenIndices) {
        for (int idx : writtenIndices) {
            if (idx >= 0 && idx < COMPOSITE_COLOR_ATTACHMENTS) {
                int tmp = compositeReadTex[idx];
                compositeReadTex[idx] = compositeWriteTex[idx];
                compositeWriteTex[idx] = tmp;
            }
        }
    }

    /**
     * Bind the composite "readable" texture for a given colortex index.
     * Use this during composite/deferred/final passes to read from the latest
     * composite output (or scene gbuffer data if no prior pass wrote to that index).
     */
    public void bindCompositeReadTexture(int colortexIndex, int textureUnit) {
        if (colortexIndex >= 0 && colortexIndex < COMPOSITE_COLOR_ATTACHMENTS) {
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + textureUnit);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, compositeReadTex[colortexIndex]);
        }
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
     * Get the current composite "readable" texture for a colortex index.
     * Returns the scene texture if no composite pass has written to this index yet.
     */
    public int getCompositeReadTexture(int colortexIndex) {
        if (colortexIndex >= 0 && colortexIndex < COMPOSITE_COLOR_ATTACHMENTS) {
            return compositeReadTex[colortexIndex];
        }
        return 0;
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
     * Sets all 8 draw buffers active, clears to black, then initializes
     * colortex1 and colortex6 with default normals (0.5, 0.5, 1.0, 1.0)
     * to prevent deferred/composite passes from reading garbage normals for sky pixels.
     */
    public void clearSceneFbo() {
        bindSceneFbo();
        // Ensure all 8 attachments are active for clearing
        GL20.glDrawBuffers(new int[]{
                GL30.GL_COLOR_ATTACHMENT0, GL30.GL_COLOR_ATTACHMENT1,
                GL30.GL_COLOR_ATTACHMENT2, GL30.GL_COLOR_ATTACHMENT3,
                GL30.GL_COLOR_ATTACHMENT4, GL30.GL_COLOR_ATTACHMENT5,
                GL30.GL_COLOR_ATTACHMENT6, GL30.GL_COLOR_ATTACHMENT7
        });
        GL11.glClearColor(0, 0, 0, 0);
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
        // Default normals: encoded (0,0,1) = (0.5, 0.5, 1.0) for surfaces facing camera
        GL30.glClearBufferfv(GL11.GL_COLOR, 1, new float[]{0.5f, 0.5f, 1.0f, 1.0f});
        GL30.glClearBufferfv(GL11.GL_COLOR, 6, new float[]{0.5f, 0.5f, 1.0f, 1.0f});
        // Reset to single draw buffer so non-intercepted MC rendering
        // (which has one fragment output) doesn't write undefined values to colortex1-7.
        // ShaderBridge will set proper DRAWBUFFERS when gbuffers programs bind.
        GL20.glDrawBuffers(new int[]{GL30.GL_COLOR_ATTACHMENT0});
    }

    /**
     * Clear the shadow FBO.
     */
    public void clearShadowFbo() {
        bindShadowFbo();
        GL11.glClear(GL11.GL_DEPTH_BUFFER_BIT | GL11.GL_COLOR_BUFFER_BIT);
    }

    /**
     * Initialize G-buffer textures (colortex1-3) with sensible defaults.
     * Called before pipeline execution when gbuffers are not yet integrated.
     *
     * colortex1 = (0.5, 0.5, 1.0, 1.0) — default view-space normal (facing camera)
     *   Encoding: normal.xyz * 0.5 + 0.5, so (0.5,0.5,1.0) = normal(0,0,1)
     *   This ensures the composite chain's lighting calculations produce non-black output
     *   even without actual gbuffers normal data.
     * colortex2 = (0.0, 0.0, 0.0, 1.0) — no specular
     * colortex3 = (0.0, 0.0, 0.0, 0.0) — empty
     */
    public void initializeGbufferDefaults() {
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, sceneFbo);
        // Enable draw to attachments 1-3 so glClearBufferfv can target them
        GL20.glDrawBuffers(new int[]{
                GL30.GL_COLOR_ATTACHMENT0, GL30.GL_COLOR_ATTACHMENT1,
                GL30.GL_COLOR_ATTACHMENT2, GL30.GL_COLOR_ATTACHMENT3
        });
        GL30.glClearBufferfv(GL11.GL_COLOR, 1, new float[]{0.5f, 0.5f, 1.0f, 1.0f});
        GL30.glClearBufferfv(GL11.GL_COLOR, 2, new float[]{0.0f, 0.0f, 0.0f, 1.0f});
        GL30.glClearBufferfv(GL11.GL_COLOR, 3, new float[]{0.0f, 0.0f, 0.0f, 0.0f});

        // Restore standard draw buffers for subsequent rendering
        GL20.glDrawBuffers(new int[]{
                GL30.GL_COLOR_ATTACHMENT0, GL30.GL_COLOR_ATTACHMENT1,
                GL30.GL_COLOR_ATTACHMENT2, GL30.GL_COLOR_ATTACHMENT3
        });
    }

    /**
     * Apply color texture format declarations from the shader pack.
     * Recreates scene and composite textures with the correct GL internal formats.
     * Must be called after initialize() and before the first frame render.
     *
     * This is critical for correct rendering: shader packs declare formats like RGB8
     * (clamps values to [0,1]) vs RGBA16F (no clamping). Using the wrong format causes
     * over-bright colors (white sky) or precision loss.
     *
     * @param formatNames map of colortex index → format name (e.g., 0→"R11F_G11F_B10F")
     */
    public void applyColorTextureFormats(java.util.Map<Integer, String> formatNames) {
        boolean anyChanged = false;
        for (java.util.Map.Entry<Integer, String> entry : formatNames.entrySet()) {
            int idx = entry.getKey();
            String name = entry.getValue();
            if (idx >= 0 && idx < COMPOSITE_COLOR_ATTACHMENTS) {
                TexFormat fmt = FORMAT_MAP.get(name);
                if (fmt != null) {
                    colorFormats[idx] = fmt;
                    anyChanged = true;
                    LOGGER.info("[MCCS] colortex{} format: {} (GL 0x{})",
                            idx, name, Integer.toHexString(fmt.internalFormat));
                } else {
                    LOGGER.warn("[MCCS] Unknown colortex format '{}' for colortex{}, using default RGBA8",
                            name, idx);
                }
            } else if (idx >= COMPOSITE_COLOR_ATTACHMENTS) {
                LOGGER.debug("[MCCS] colortex{} format '{}' ignored (only colortex0-{} supported)",
                        idx, name, COMPOSITE_COLOR_ATTACHMENTS - 1);
            }
        }

        if (!anyChanged) return;

        // Delete and recreate color textures with correct formats
        for (int i = 0; i < COMPOSITE_COLOR_ATTACHMENTS; i++) {
            if (colorTextures[i] != 0) {
                GL11.glDeleteTextures(colorTextures[i]);
                colorTextures[i] = 0;
            }
            if (altColorTextures[i] != 0) {
                GL11.glDeleteTextures(altColorTextures[i]);
                altColorTextures[i] = 0;
            }
        }

        // Recreate scene color textures with correct formats
        for (int i = 0; i < COMPOSITE_COLOR_ATTACHMENTS; i++) {
            colorTextures[i] = createFormattedColorTexture(sceneWidth, sceneHeight, i);
        }
        attachSceneTextures();
        checkFramebufferComplete("scene (reformatted)");

        // Recreate alt composite textures with matching formats
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, compositeFbo);
        for (int i = 0; i < COMPOSITE_COLOR_ATTACHMENTS; i++) {
            altColorTextures[i] = createFormattedColorTexture(sceneWidth, sceneHeight, i);
            GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER,
                    GL30.GL_COLOR_ATTACHMENT0 + i, GL11.GL_TEXTURE_2D, altColorTextures[i], 0);
        }
        checkFramebufferComplete("composite (reformatted)");
        resetCompositeState();
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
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
        // Create color textures (colortex0-7 for full composite chain support)
        // colortex0-3: attached to scene FBO for gbuffer rendering
        // colortex4-7: used by deferred/composite passes but not attached to scene FBO
        // Uses per-colortex format from shader pack declarations (default: RGBA8)
        for (int i = 0; i < COMPOSITE_COLOR_ATTACHMENTS; i++) {
            colorTextures[i] = createFormattedColorTexture(sceneWidth, sceneHeight, i);
        }

        // Create depth textures matching Minecraft's mainRenderTarget format exactly:
        // GL_DEPTH_COMPONENT (unsized) + GL_FLOAT → resolves to DEPTH_COMPONENT32F on macOS
        for (int i = 0; i < MAX_DEPTH_TEXTURES; i++) {
            depthTextures[i] = createSceneDepthTexture(sceneWidth, sceneHeight);
        }
    }

    private void attachSceneTextures() {
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, sceneFbo);

        // Attach all 8 color textures to support DRAWBUFFERS directives
        // that reference colortex4-7 (e.g., DRAWBUFFERS:0361 uses colortex6).
        // macOS GL 4.1 supports up to 8 color attachments.
        for (int i = 0; i < COMPOSITE_COLOR_ATTACHMENTS; i++) {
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
        // shadowTex0 is used via sampler2DShadow — enable depth comparison mode.
        // Without this, macOS Metal rejects sampler2DShadow on non-compare textures.
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, shadowTex0);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL14.GL_TEXTURE_COMPARE_MODE, GL30.GL_COMPARE_REF_TO_TEXTURE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL14.GL_TEXTURE_COMPARE_FUNC, GL11.GL_LEQUAL);

        // shadowTex1 is raw depth (sampler2D, no comparison) — no compare mode needed.
        shadowTex1 = createShadowDepthTexture(shadowMapSize, shadowMapSize);
        shadowColor0 = createColorTexture(shadowMapSize, shadowMapSize);
        shadowColor1 = createColorTexture(shadowMapSize, shadowMapSize);

        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER,
                GL30.GL_DEPTH_ATTACHMENT, GL11.GL_TEXTURE_2D, shadowTex0, 0);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER,
                GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, shadowColor0, 0);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER,
                GL30.GL_COLOR_ATTACHMENT1, GL11.GL_TEXTURE_2D, shadowColor1, 0);

        checkFramebufferComplete("shadow");
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
    }

    private void createCompositeFramebuffers() {
        // Create alternate textures for the composite flip system.
        // Each colortex 0-7 needs an "alt" texture so that composite passes can
        // read from one while writing to the other, avoiding read-write feedback.
        // Uses per-colortex format matching scene textures (default: RGBA8).
        for (int i = 0; i < COMPOSITE_COLOR_ATTACHMENTS; i++) {
            altColorTextures[i] = createFormattedColorTexture(sceneWidth, sceneHeight, i);
        }

        // Single composite FBO — textures are dynamically attached per-pass.
        // NO depth attachment: depth testing is disabled during composite passes
        // (glDisable(GL_DEPTH_TEST) + glDepthMask(false)).
        // Composite shaders read depth via the depthtex0 sampler (texture unit 20).
        compositeFbo = GL30.glGenFramebuffers();
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, compositeFbo);

        // Attach alt textures as initial writable targets (8 color attachments)
        for (int i = 0; i < COMPOSITE_COLOR_ATTACHMENTS; i++) {
            GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER,
                    GL30.GL_COLOR_ATTACHMENT0 + i, GL11.GL_TEXTURE_2D, altColorTextures[i], 0);
        }
        checkFramebufferComplete("composite");

        // Initialize flip state: readable = scene textures, writable = alt textures
        resetCompositeState();

        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
    }

    /**
     * Create a color texture with RGBA16F format.
     * Used for shadow color textures which always need full-precision HDR.
     */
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
     * Create a color texture with the format specified for the given colortex index.
     * Uses the shader pack's declared format or DEFAULT_COLORTEX_FORMAT (RGBA8).
     * Both scene textures and alt composite textures use the same per-index format
     * so the composite flip system works correctly.
     */
    private int createFormattedColorTexture(int width, int height, int colortexIndex) {
        TexFormat fmt = (colortexIndex >= 0 && colortexIndex < colorFormats.length
                && colorFormats[colortexIndex] != null)
                ? colorFormats[colortexIndex]
                : DEFAULT_COLORTEX_FORMAT;

        int tex = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, fmt.internalFormat,
                width, height, 0, fmt.pixelFormat, fmt.pixelType, (java.nio.ByteBuffer) null);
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

    /**
     * Create a 256x256 RGB noise texture for noisetex sampler.
     * Random noise values, matching OptiFine/Iris built-in noise texture behavior.
     */
    private void createNoiseTexture() {
        int size = 256;
        java.nio.ByteBuffer buf = org.lwjgl.BufferUtils.createByteBuffer(size * size * 3);
        java.util.Random rng = new java.util.Random(0); // Fixed seed for reproducibility
        for (int i = 0; i < size * size; i++) {
            buf.put((byte) rng.nextInt(256));
            buf.put((byte) rng.nextInt(256));
            buf.put((byte) rng.nextInt(256));
        }
        buf.flip();

        noiseTexture = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, noiseTexture);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGB8,
                size, size, 0, GL11.GL_RGB, GL11.GL_UNSIGNED_BYTE, buf);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL11.GL_REPEAT);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL11.GL_REPEAT);
    }

    /**
     * Create 1x1 dummy textures for normals and specular.
     * Prevents garbage data when shader packs sample these but we don't
     * have actual PBR atlas textures from MC's model data.
     *
     * Normal: (128, 128, 255, 255) → tangent-space flat normal (0.5, 0.5, 1.0)
     * Specular: (0, 0, 0, 0) → no specularity
     */
    private void createDummyTextures() {
        java.nio.ByteBuffer buf = org.lwjgl.BufferUtils.createByteBuffer(4);

        // Dummy normal: flat surface normal in tangent space
        // Decoded in shader as: normal = texture.rgb * 2.0 - 1.0 → (0, 0, 1) = straight up
        dummyNormalTexture = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, dummyNormalTexture);
        buf.put((byte) 128).put((byte) 128).put((byte) 255).put((byte) 255).flip();
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8,
                1, 1, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buf);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);

        // Dummy specular: no specularity
        dummySpecularTexture = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, dummySpecularTexture);
        buf.clear();
        buf.put((byte) 0).put((byte) 0).put((byte) 0).put((byte) 0).flip();
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8,
                1, 1, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buf);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);

        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
        LOGGER.info("Dummy textures created: normal={}, specular={}", dummyNormalTexture, dummySpecularTexture);
    }

    /**
     * Bind the dummy normal texture to a texture unit.
     */
    public void bindDummyNormalTexture(int textureUnit) {
        if (dummyNormalTexture != 0) {
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + textureUnit);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, dummyNormalTexture);
        }
    }

    /**
     * Bind the dummy specular texture to a texture unit.
     */
    public void bindDummySpecularTexture(int textureUnit) {
        if (dummySpecularTexture != 0) {
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + textureUnit);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, dummySpecularTexture);
        }
    }

    /**
     * Bind the noise texture to a texture unit.
     */
    public void bindNoiseTexture(int textureUnit) {
        if (noiseTexture != 0) {
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + textureUnit);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, noiseTexture);
        }
    }

    public int getNoiseTexture() { return noiseTexture; }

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
        // Depth copy FBO references deleted textures — must recreate
        if (depthCopyDrawFbo != 0) {
            GL30.glDeleteFramebuffers(depthCopyDrawFbo);
            depthCopyDrawFbo = 0;
        }
    }

    private void deleteCompositeTextures() {
        for (int i = 0; i < COMPOSITE_COLOR_ATTACHMENTS; i++) {
            if (altColorTextures[i] != 0) {
                GL11.glDeleteTextures(altColorTextures[i]);
                altColorTextures[i] = 0;
            }
            compositeReadTex[i] = 0;
            compositeWriteTex[i] = 0;
        }
        if (compositeFbo != 0) { GL30.glDeleteFramebuffers(compositeFbo); compositeFbo = 0; }
    }

    /**
     * Dispose all GL resources.
     */
    public void dispose() {
        if (!initialized) return;

        deleteSceneTextures();
        deleteCompositeTextures();

        if (depthCopyDrawFbo != 0) { GL30.glDeleteFramebuffers(depthCopyDrawFbo); depthCopyDrawFbo = 0; }
        if (sceneFbo != 0) { GL30.glDeleteFramebuffers(sceneFbo); sceneFbo = 0; }
        if (shadowFbo != 0) { GL30.glDeleteFramebuffers(shadowFbo); shadowFbo = 0; }

        if (shadowTex0 != 0) { GL11.glDeleteTextures(shadowTex0); shadowTex0 = 0; }
        if (shadowTex1 != 0) { GL11.glDeleteTextures(shadowTex1); shadowTex1 = 0; }
        if (shadowColor0 != 0) { GL11.glDeleteTextures(shadowColor0); shadowColor0 = 0; }
        if (shadowColor1 != 0) { GL11.glDeleteTextures(shadowColor1); shadowColor1 = 0; }
        if (noiseTexture != 0) { GL11.glDeleteTextures(noiseTexture); noiseTexture = 0; }
        if (dummyNormalTexture != 0) { GL11.glDeleteTextures(dummyNormalTexture); dummyNormalTexture = 0; }
        if (dummySpecularTexture != 0) { GL11.glDeleteTextures(dummySpecularTexture); dummySpecularTexture = 0; }

        initialized = false;
        LOGGER.debug("FramebufferManager disposed");
    }

    /**
     * Copy the scene depth buffer (depthtex0) to the opaque-only depth (depthtex1).
     * Must be called AFTER opaque terrain + entities render but BEFORE translucent terrain.
     *
     * Composite passes use depthtex0 (includes translucent) vs depthtex1 (opaque only)
     * to detect translucent blocks: z1 > z0 means a translucent surface is in front.
     *
     * Uses FBO blit for GPU-side copy (no CPU readback).
     */
    /** Persistent FBO for depth copy destination (avoids per-frame alloc). 0=not created, -1=use fallback. */
    private int depthCopyDrawFbo;

    /** Log counter for depth copy diagnostics. */
    private int depthCopyLogCount = 0;

    /** Whether to use glCopyTexSubImage2D fallback for depth copy. */
    private boolean depthCopyUseFallback = false;

    public void copyDepthToOpaque() {
        if (depthTextures[0] == 0 || depthTextures[1] == 0) return;

        // Drain any pre-existing GL errors
        while (GL11.glGetError() != 0) { /* drain */ }

        if (!depthCopyUseFallback) {
            // Primary path: FBO blit (GPU-side, optimal).
            // Use scene FBO as read source — it already has depthTextures[0] attached
            // and is known framebuffer-complete.
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, sceneFbo);

            // Lazily create a persistent depth-only draw FBO for depthtex1.
            if (depthCopyDrawFbo == 0) {
                depthCopyDrawFbo = GL30.glGenFramebuffers();
                GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, depthCopyDrawFbo);
                GL30.glFramebufferTexture2D(GL30.GL_DRAW_FRAMEBUFFER,
                        GL30.GL_DEPTH_ATTACHMENT, GL11.GL_TEXTURE_2D, depthTextures[1], 0);
                // No color attachments needed — explicitly set draw buffer to NONE.
                GL20.glDrawBuffers(new int[]{ GL11.GL_NONE });

                int status = GL30.glCheckFramebufferStatus(GL30.GL_DRAW_FRAMEBUFFER);
                if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
                    LOGGER.warn("[MCCS] Depth-only draw FBO incomplete (0x{}), switching to fallback",
                            Integer.toHexString(status));
                    GL30.glDeleteFramebuffers(depthCopyDrawFbo);
                    depthCopyDrawFbo = 0;
                    depthCopyUseFallback = true;
                    // Fall through to fallback below
                } else {
                    LOGGER.info("[MCCS] depthCopy draw FBO created (depth-only, depthtex1={})", depthTextures[1]);
                }
            } else {
                GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, depthCopyDrawFbo);
            }

            if (!depthCopyUseFallback) {
                GL30.glBlitFramebuffer(
                        0, 0, sceneWidth, sceneHeight,
                        0, 0, sceneWidth, sceneHeight,
                        GL11.GL_DEPTH_BUFFER_BIT, GL11.GL_NEAREST);

                int err = GL11.glGetError();
                if (err != 0) {
                    if (depthCopyLogCount < 3) {
                        LOGGER.warn("[MCCS] glBlitFramebuffer depth error 0x{}, switching to fallback",
                                Integer.toHexString(err));
                    }
                    // Blit failed — switch to fallback for all future frames
                    depthCopyUseFallback = true;
                    GL30.glDeleteFramebuffers(depthCopyDrawFbo);
                    depthCopyDrawFbo = 0;
                    // Do the fallback immediately for this frame
                } else if (depthCopyLogCount < 3) {
                    LOGGER.info("[MCCS] copyDepthToOpaque blit OK (depthtex0={} → depthtex1={}, {}x{})",
                            depthTextures[0], depthTextures[1], sceneWidth, sceneHeight);
                }
            }
        }

        if (depthCopyUseFallback) {
            // Fallback: glCopyTexSubImage2D.
            // For depth-format textures, reads from the framebuffer's depth buffer
            // (OpenGL 4.1 spec §3.8.5). Works even if depth-only FBO blit fails.
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, sceneFbo);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, depthTextures[1]);
            GL11.glCopyTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, 0, 0, 0, sceneWidth, sceneHeight);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);

            int err = GL11.glGetError();
            if (err != 0 && depthCopyLogCount < 3) {
                LOGGER.error("[MCCS] copyDepthToOpaque fallback error: 0x{}", Integer.toHexString(err));
            } else if (depthCopyLogCount < 3) {
                LOGGER.info("[MCCS] copyDepthToOpaque fallback OK (glCopyTexSubImage2D, {}x{})",
                        sceneWidth, sceneHeight);
            }
        }

        depthCopyLogCount++;

        // Restore scene FBO binding
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, sceneFbo);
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
