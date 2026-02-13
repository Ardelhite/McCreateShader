package com.novacraft.client.shader.pipeline;

import com.novacraft.client.shader.framebuffer.FramebufferManager;
import com.novacraft.client.shader.pack.ShaderPackManager;
import com.novacraft.client.shader.pipeline.GbuffersProgram;
import com.novacraft.client.shader.pipeline.ShaderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.logging.LogUtils;
import net.minecraft.client.renderer.ShaderInstance;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL40;
import org.slf4j.Logger;

import java.util.HashMap;
import java.util.Map;

/**
 * Bridge between Minecraft's ShaderInstance and our gbuffers programs.
 *
 * When MC applies a shader (e.g., rendertype_solid), the bridge:
 * 1. Maps the shader name to a GbuffersProgram.Type
 * 2. Binds our gbuffers program instead of MC's
 * 3. Sets up uniforms (matrices, camera, environment)
 * 4. Configures samplers (texture atlas, lightmap)
 *
 * This allows MC's geometry to be rendered through our gbuffers shaders,
 * enabling MRT output (color, normals, specular) to the scene FBO.
 */
public final class ShaderBridge {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final ShaderBridge INSTANCE = new ShaderBridge();

    /** Mapping from MC shader name → gbuffers program type. */
    private final Map<String, GbuffersProgram.Type> shaderNameToType = new HashMap<>();

    /** Currently active gbuffers program (set during swap, cleared during restore). */
    private GbuffersProgram activeGbuffers;

    /** Saved MC program ID to restore after gbuffers draw. */
    private int savedMcProgramId = 0;

    /** Log counter for initial frames. */
    private int loggedApplyCount = 0;

    /**
     * Pending per-draw matrices captured from VertexBuffer.drawWithShader().
     * These contain per-chunk translation that RenderSystem matrices lack.
     */
    private final float[] pendingModelView = new float[16];
    private final float[] pendingProjection = new float[16];
    private boolean hasPendingMatrices = false;

    // --- Terrain rendering state (renderChunkLayer path) ---

    /** True while inside a renderChunkLayer() call with a mapped gbuffers type. */
    private boolean terrainActive = false;

    /** The gbuffers program to use for terrain draws. */
    private GbuffersProgram terrainGbuffers;

    /** Camera view matrix (no chunk offset) and projection from renderChunkLayer. */
    private final float[] terrainBaseModelView = new float[16];
    private final float[] terrainProjection = new float[16];

    /** Whether the current draw() call has our terrain program swapped in. */
    private boolean terrainDrawSwapped = false;

    /** MC program ID saved/restored per-draw during terrain rendering. */
    private int terrainSavedMcProgramId;

    /** Log counter for terrain interception. */
    private int terrainLogCount = 0;

    /** Reusable buffers for per-chunk modelView and MVP computation. */
    private final float[] terrainPerChunkMV = new float[16];
    private final float[] terrainMvpBuffer = new float[16];

    /** Identity matrix for texture coordinate transforms (gl_TextureMatrix[0]). */
    private static final float[] IDENTITY_MATRIX = {
            1, 0, 0, 0,  0, 1, 0, 0,  0, 0, 1, 0,  0, 0, 0, 1
    };

    /**
     * Lightmap texture matrix (gl_TextureMatrix[1]).
     * MC stores lightmap coords as raw short values (0-240) in UV2.
     * Scale = 1/256 maps 240 → 0.9375.  Offset = 1/32 = half-texel for 16x16 lightmap.
     */
    private static final float[] LIGHTMAP_TEXTURE_MATRIX = {
            1f / 256f, 0, 0, 0,
            0, 1f / 256f, 0, 0,
            0, 0, 1, 0,
            1f / 32f, 1f / 32f, 0, 1
    };

    /** Saved blend state for entity/sky draw path (trySwapBeforeDraw/tryRestoreAfterDraw). */
    private boolean savedBlendEnabled = false;

    /** Whether per-draw-buffer blend is active for entity/sky path. */
    private boolean entityUsingPerBufferBlend = false;

    /** Saved blend state for terrain draw path (swapForTerrainDraw/restoreAfterTerrainDraw). */
    private boolean terrainSavedBlendEnabled = false;

    /** Whether per-draw-buffer blend is active (for water MRT rendering). */
    private boolean terrainUsingPerBufferBlend = false;

    /** Shadow pass program for terrain rendering. */
    private ShadowProgram shadowPassProgram;
    private boolean terrainUsingShadowProgram = false;

    /** The gbuffers type for the current terrain render (for mc_Entity defaults). */
    private GbuffersProgram.Type terrainGbuffersType;

    /** Reusable buffer for normal matrix (3x3). */
    private final float[] normalMatrixBuffer = new float[9];

    /** Reusable buffers for inverse matrices. */
    private final float[] mvInverseBuffer = new float[16];
    private final float[] projInverseBuffer = new float[16];

    // ========== Render phase tracking ==========

    /**
     * Render phase tracking for routing MC shaders to the correct gbuffers program.
     * MC's position_color shader is used for BOTH sky dome and debug lines/other geometry.
     * During SKY phase, position_color → SKY_BASIC instead of BASIC.
     */
    public enum RenderPhase { NONE, SKY }

    private RenderPhase renderPhase = RenderPhase.NONE;
    private int skyPhaseLogCount = 0;

    /**
     * Clean camera view matrix WITHOUT view bobbing.
     * Computed from Camera.getXRot()/getYRot() in GameRendererMixin.
     * In Iris, gbufferModelView for composite passes is the camera rotation WITHOUT bobbing.
     * This prevents sunPosition and lighting from oscillating with walking.
     */
    private final float[] cleanCameraView = new float[16];
    private boolean hasCleanCameraView = false;

    /**
     * Reordered camera view matrix: camera * bob (Iris convention).
     *
     * Vanilla MC applies bobbing BEFORE camera rotation: poseStack = bob * camera.
     * Iris reorders to: camera * bob. This matters because composite pass reconstruction
     * does: worldPos = gbufferModelViewInverse * viewPos = camera_inv * viewPos.
     *
     * With vanilla order (bob * camera), the residual = camera_inv * bob * camera,
     * which ROTATES with camera angle → visible oscillation.
     * With Iris order (camera * bob), the residual = just bob (camera-independent) → stable.
     */
    private final float[] reorderedCameraView = new float[16];
    private boolean hasReorderedCamera = false;

    /**
     * Debob matrix for entity/sky rendering: bob_inv = camera * inverse(terrainBase).
     * Applied to per-draw modelView to remove bobbing: debob * perDrawMV = camera * entityTransform.
     */
    private final float[] debobMatrix = new float[16];
    private boolean hasDebobMatrix = false;

    /** Reusable buffer for entity debobbed modelView. */
    private final float[] entityDebobBuffer = new float[16];

    /** Scratch buffers for matrix computation. */
    private final float[] tempMatrix1 = new float[16];
    private final float[] tempMatrix2 = new float[16];

    /**
     * Frame-constant base camera view matrix, captured from setTerrainActive() or pipeline.
     * This includes view bobbing (from PoseStack in renderChunkLayer).
     */
    private final float[] frameCameraView = new float[16];
    private final float[] frameCameraProjection = new float[16];
    private boolean hasFrameCameraView = false;

    private ShaderBridge() {
        // Terrain rendering
        shaderNameToType.put("rendertype_solid", GbuffersProgram.Type.TERRAIN);
        shaderNameToType.put("rendertype_cutout", GbuffersProgram.Type.TERRAIN);
        shaderNameToType.put("rendertype_cutout_mipped", GbuffersProgram.Type.TERRAIN);

        // Translucent / water
        shaderNameToType.put("rendertype_translucent", GbuffersProgram.Type.WATER);
        shaderNameToType.put("rendertype_translucent_moving_block", GbuffersProgram.Type.WATER);
        shaderNameToType.put("rendertype_tripwire", GbuffersProgram.Type.WATER);

        // Entities
        shaderNameToType.put("rendertype_entity_solid", GbuffersProgram.Type.ENTITIES);
        shaderNameToType.put("rendertype_entity_cutout", GbuffersProgram.Type.ENTITIES);
        shaderNameToType.put("rendertype_entity_cutout_no_cull", GbuffersProgram.Type.ENTITIES);
        shaderNameToType.put("rendertype_entity_cutout_no_cull_z_offset", GbuffersProgram.Type.ENTITIES);
        shaderNameToType.put("rendertype_entity_translucent", GbuffersProgram.Type.ENTITIES);
        shaderNameToType.put("rendertype_entity_translucent_cull", GbuffersProgram.Type.ENTITIES);
        shaderNameToType.put("rendertype_entity_smooth_cutout", GbuffersProgram.Type.ENTITIES);
        shaderNameToType.put("rendertype_entity_no_outline", GbuffersProgram.Type.ENTITIES);
        shaderNameToType.put("rendertype_item_entity_translucent_cull", GbuffersProgram.Type.ENTITIES);

        // Block entities
        shaderNameToType.put("rendertype_entity_decal", GbuffersProgram.Type.BLOCK);

        // Text
        shaderNameToType.put("rendertype_text", GbuffersProgram.Type.TEXTURED);
        shaderNameToType.put("rendertype_text_background", GbuffersProgram.Type.TEXTURED);
        shaderNameToType.put("rendertype_text_intensity", GbuffersProgram.Type.TEXTURED);
        shaderNameToType.put("rendertype_text_see_through", GbuffersProgram.Type.TEXTURED);
        shaderNameToType.put("rendertype_text_background_see_through", GbuffersProgram.Type.TEXTURED);
        shaderNameToType.put("rendertype_text_intensity_see_through", GbuffersProgram.Type.TEXTURED);

        // Basic (position + color)
        shaderNameToType.put("position_color", GbuffersProgram.Type.BASIC);
        shaderNameToType.put("rendertype_lines", GbuffersProgram.Type.BASIC);

        // Clouds
        shaderNameToType.put("rendertype_clouds", GbuffersProgram.Type.CLOUDS);

        // Armor glint
        shaderNameToType.put("rendertype_armor_cutout_no_cull", GbuffersProgram.Type.ARMOR_GLINT);
        shaderNameToType.put("rendertype_glint", GbuffersProgram.Type.ARMOR_GLINT);
        shaderNameToType.put("rendertype_glint_direct", GbuffersProgram.Type.ARMOR_GLINT);
        shaderNameToType.put("rendertype_glint_translucent", GbuffersProgram.Type.ARMOR_GLINT);
        shaderNameToType.put("rendertype_entity_glint", GbuffersProgram.Type.ARMOR_GLINT);
        shaderNameToType.put("rendertype_entity_glint_direct", GbuffersProgram.Type.ARMOR_GLINT);
    }

    public static ShaderBridge getInstance() {
        return INSTANCE;
    }

    /**
     * Called by VertexBufferMixin before ShaderInstance.apply() to capture
     * the per-draw model-view and projection matrices.
     *
     * VertexBuffer.drawWithShader() passes per-chunk translated matrices
     * that RenderSystem matrices don't include.
     */
    public void setPendingDrawMatrices(Matrix4f modelView, Matrix4f projection) {
        modelView.get(pendingModelView);
        projection.get(pendingProjection);
        hasPendingMatrices = true;
    }

    /**
     * Swap MC's active shader program with our gbuffers program before the draw call.
     *
     * Called from VertexBufferMixin AFTER the VAO is bound and vertex format is set up.
     * This ensures the GL state is fully configured for the draw:
     * - VAO is bound (required on macOS Metal core profile)
     * - Vertex attribute pointers match our gbuffers program layout
     * - MC's textures are already bound via RenderSystem
     *
     * @param shaderName the MC shader name (e.g., "rendertype_solid")
     */
    public void trySwapBeforeDraw(String shaderName) {
        ShaderPackManager manager = ShaderPackManager.getInstance();
        if (!manager.isShadersActive()) return;

        ShaderPipeline pipeline = manager.getActivePipeline();
        if (!pipeline.isFrameActive()) return;

        // Skip during shadow pass — let MC's default shaders handle depth rendering
        if (pipeline.isShadowPassActive()) return;

        // Only intercept during level rendering (not GUI)
        if (!pipeline.isInLevelRender()) return;

        // Strip namespace prefix if present
        String cleanName = shaderName.contains(":") ?
                shaderName.substring(shaderName.indexOf(':') + 1) : shaderName;

        GbuffersProgram.Type type = shaderNameToType.get(cleanName);
        if (type == null) return;

        // Override type for sky rendering phase.
        // MC's position_color and position_tex shaders are used for both sky dome
        // and other geometry (debug lines, etc.). During sky rendering, route them
        // to the dedicated sky gbuffers programs which have correct DRAWBUFFERS
        // and sky-specific fragment processing.
        if (renderPhase == RenderPhase.SKY) {
            if (type == GbuffersProgram.Type.BASIC) {
                GbuffersProgram skyBasic = pipeline.getGbuffersProgram(GbuffersProgram.Type.SKY_BASIC);
                if (skyBasic != null && skyBasic.isCompiled()) {
                    type = GbuffersProgram.Type.SKY_BASIC;
                    if (skyPhaseLogCount < 3) {
                        LOGGER.info("[MCCS] Sky phase: {} overridden BASIC → SKY_BASIC (program={})",
                                cleanName, skyBasic.getProgramId());
                        skyPhaseLogCount++;
                    }
                } else {
                    LOGGER.warn("[MCCS] Sky phase: {} wanted SKY_BASIC but program null={} compiled={}",
                            cleanName, skyBasic == null, skyBasic != null && skyBasic.isCompiled());
                }
            } else if (type == GbuffersProgram.Type.TEXTURED) {
                GbuffersProgram skyTex = pipeline.getGbuffersProgram(GbuffersProgram.Type.SKY_TEXTURED);
                if (skyTex != null && skyTex.isCompiled()) {
                    type = GbuffersProgram.Type.SKY_TEXTURED;
                    if (skyPhaseLogCount < 3) {
                        LOGGER.info("[MCCS] Sky phase: {} overridden TEXTURED → SKY_TEXTURED (program={})",
                                cleanName, skyTex.getProgramId());
                        skyPhaseLogCount++;
                    }
                }
            } else {
                if (skyPhaseLogCount < 3) {
                    LOGGER.info("[MCCS] Sky phase: {} type={} (no override)", cleanName, type);
                    skyPhaseLogCount++;
                }
            }
        } else if ("position_color".equals(cleanName) && loggedApplyCount < 8) {
            // Log position_color calls OUTSIDE sky phase (should NOT happen during renderSky)
            LOGGER.info("[MCCS] Non-sky position_color draw: renderPhase={}", renderPhase);
        }

        GbuffersProgram program = pipeline.getGbuffersProgram(type);
        if (program == null || !program.isCompiled()) return;

        // Drain any pre-existing GL errors before our operations
        while (GL11.glGetError() != 0) { /* drain */ }

        // Save MC's currently active program so we can restore it after the draw
        savedMcProgramId = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);

        // Ensure scene FBO is bound — MC's rendering code may have re-bound the
        // original main render target FBO directly (bypassing our frameBufferId swap).
        FramebufferManager fbm = pipeline.getFramebufferManager();
        int currentFbo = GL11.glGetInteger(GL30.GL_FRAMEBUFFER_BINDING);
        if (currentFbo != fbm.getSceneFbo()) {
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fbm.getSceneFbo());
        }

        // Bind our gbuffers program (replaces MC's program for this draw call)
        program.bind();

        // Set MRT drawBuffers based on the program's DRAWBUFFERS directive.
        // E.g., DRAWBUFFERS:0361 → {ATTACHMENT0, ATTACHMENT3, ATTACHMENT6, ATTACHMENT1}
        // This maps fragment output locations to the correct colortex targets.
        GL20.glDrawBuffers(program.getGlDrawBuffers());

        // Use per-draw matrices from VertexBuffer.drawWithShader() if available,
        // otherwise fall back to RenderSystem matrices.
        boolean usedPendingMatrices = hasPendingMatrices;
        float[] perDrawMV;
        float[] perDrawProj;
        if (hasPendingMatrices) {
            perDrawMV = pendingModelView;
            perDrawProj = pendingProjection;
            hasPendingMatrices = false;
        } else {
            perDrawMV = matrixToArray(RenderSystem.getModelViewMatrix());
            perDrawProj = matrixToArray(RenderSystem.getProjectionMatrix());
        }

        float[] mvp = new float[16];
        multiplyMatrix4(perDrawProj, perDrawMV, mvp);

        // Set Iris-style frame-constant matrices (gbufferModelView = camera view WITHOUT bobbing).
        // Prefer the clean (non-bobbed) matrix captured before bobHurt/bobView.
        // This matches Iris behavior and prevents shadow/VL oscillation with walking.
        float[] irisModelView;
        float[] irisProjection;
        if (hasCleanCameraView) {
            irisModelView = cleanCameraView;
            irisProjection = hasFrameCameraView ? frameCameraProjection
                    : matrixToArray(RenderSystem.getProjectionMatrix());
        } else if (hasFrameCameraView) {
            irisModelView = frameCameraView;
            irisProjection = frameCameraProjection;
        } else {
            // Fallback: use pipeline's captured frame data (from previous frame)
            float[] pMV = pipeline.getCapturedModelView();
            float[] pProj = pipeline.getCapturedProjection();
            if (pMV[0] != 0 || pMV[5] != 0) { // sanity check
                irisModelView = pMV;
                irisProjection = pProj;
            } else {
                irisModelView = perDrawMV;
                irisProjection = perDrawProj;
            }
        }
        float[] irisMvp = new float[16];
        multiplyMatrix4(irisProjection, irisModelView, irisMvp);
        program.setIrisMatrices(irisModelView, irisProjection, irisMvp);

        // Set per-draw compat matrices (gl_ModelViewMatrix = per-entity MV, includes bobbing)
        program.setCompatMatrices(perDrawMV, perDrawProj, mvp);

        // Set inverse matrices (gbufferModelViewInverse = inverse of base camera view).
        // Shader: position = gbufferModelViewInverse * gl_ModelViewMatrix * V → world-space
        invertMatrix4(irisModelView, mvInverseBuffer);
        invertMatrix4(irisProjection, projInverseBuffer);
        program.setInverseMatrices(mvInverseBuffer, projInverseBuffer);

        // Set texture matrices (GLSL 130 gl_TextureMatrix compatibility).
        // TextureMatrix[0] = identity: MC provides pre-computed atlas UVs in UV0.
        // TextureMatrix[1] = lightmap scale: MC provides raw short values (0-240) in UV2.
        program.setTextureMatrix(0, IDENTITY_MATRIX);
        program.setTextureMatrix(1, LIGHTMAP_TEXTURE_MATRIX);

        // Set normal matrix (upper-left 3x3 of per-draw modelView)
        program.setNormalMatrix(computeNormalMatrix(perDrawMV));

        // Set frame data uniforms (camera, sun, time, weather, shadow matrices)
        pipeline.applyFrameDataToProgram(program);

        // Set sampler bindings for MC rendering context
        program.bindSamplerUnitsForMcRendering();

        // MC has already bound textures via its apply() (which ran before us).
        // Re-bind MC's textures to ensure correct state after our program switch.
        bindMcTextures();

        // Bind shadow textures from our shadow pass to their expected units.
        // shadowtex0/1 are depth textures (sampler2DShadow in GLSL) — they MUST
        // reference actual depth textures, not color textures, or macOS Metal fails.
        bindShadowTextures(pipeline);

        // Set default values for custom vertex attributes (mc_Entity, mc_midTexCoord, at_tangent).
        // Entities don't use mc_Entity, but at_tangent is critical: without it,
        // normalize(cross(vec3(0), normal)) produces NaN → black entities.
        setDefaultVertexAttributes(type);

        // Set entityColor uniform (overlay/hurt flash color).
        // Default (0,0,0,0) = no overlay. Proper value would come from MC's
        // entity render state, but zero is safe for normal rendering.
        program.setEntityColor(0, 0, 0, 0);

        // Handle blend state for MRT rendering.
        // For WATER: per-draw-buffer blend — alpha blend on buffer 0 (colortex0) only
        // so water transparency works without corrupting MRT attachments 1+.
        // For other types: fully disable blend (opaque geometry).
        savedBlendEnabled = GL11.glIsEnabled(GL11.GL_BLEND);
        if (type == GbuffersProgram.Type.WATER) {
            if (!savedBlendEnabled) {
                GL11.glEnable(GL11.GL_BLEND);
            }
            GL40.glBlendFunci(0, GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
            int numDrawBuffers = program.getDrawBufferIndices().length;
            for (int db = 1; db < numDrawBuffers; db++) {
                GL40.glBlendFunci(db, GL11.GL_ONE, GL11.GL_ZERO);
            }
            entityUsingPerBufferBlend = true;
        } else {
            if (savedBlendEnabled) {
                GL11.glDisable(GL11.GL_BLEND);
            }
            entityUsingPerBufferBlend = false;
        }

        activeGbuffers = program;

        if (loggedApplyCount < 5) {
            int glErr = GL11.glGetError();
            LOGGER.info("[MCCS] Gbuffers swap: {} → {} (program={}, pendingMat={}, glErr={})",
                    cleanName, type.getFileName(), program.getProgramId(),
                    usedPendingMatrices ? "used" : "fallback",
                    glErr == 0 ? "none" : "0x" + Integer.toHexString(glErr));
            loggedApplyCount++;
        }
    }

    /**
     * Restore MC's shader program after the gbuffers draw call.
     *
     * Called from VertexBufferMixin AFTER the draw and BEFORE MC's shader.clear().
     * Restores the MC program so MC's clear() operates on the correct program.
     */
    public void tryRestoreAfterDraw() {
        if (activeGbuffers != null) {
            activeGbuffers = null;

            // Restore MC's program so MC's shader.clear() operates on the right program
            GL20.glUseProgram(savedMcProgramId);
            savedMcProgramId = 0;

            // Restore blend state that was saved during trySwapBeforeDraw()
            if (entityUsingPerBufferBlend) {
                // Reset per-draw-buffer blend functions to default
                GL40.glBlendFunci(0, GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
                if (!savedBlendEnabled) {
                    GL11.glDisable(GL11.GL_BLEND);
                }
                entityUsingPerBufferBlend = false;
            } else if (savedBlendEnabled) {
                GL11.glEnable(GL11.GL_BLEND);
            }
            savedBlendEnabled = false;

            // Reset to single draw buffer so any non-intercepted MC rendering
            // (with a single fragment output) doesn't write undefined values to colortex1+.
            // The next trySwapBeforeDraw() will set the correct DRAWBUFFERS for its program.
            GL20.glDrawBuffers(new int[]{ GL30.GL_COLOR_ATTACHMENT0 });
        }
    }

    // ========== Terrain rendering (renderChunkLayer → VertexBuffer.draw() path) ==========

    /**
     * Called from LevelRendererTerrainMixin AFTER ShaderInstance.apply() in renderChunkLayer.
     *
     * Prepares terrain rendering: looks up the gbuffers program, caches camera matrices,
     * and briefly binds our program to pre-load frame-constant uniforms (samplers,
     * shadow textures, frame data). Then restores MC's program so MC's per-chunk
     * CHUNK_OFFSET uploads target MC's program correctly.
     *
     * @param shaderName the MC shader name (e.g., "rendertype_solid")
     * @param modelView  the camera view matrix from PoseStack (no chunk offset)
     * @param projection the projection matrix
     */
    public void setTerrainActive(String shaderName, Matrix4f modelView, Matrix4f projection) {
        ShaderPackManager manager = ShaderPackManager.getInstance();
        if (!manager.isShadersActive()) return;

        ShaderPipeline pipeline = manager.getActivePipeline();
        if (!pipeline.isFrameActive()) return;

        // During shadow pass: use shadow program instead of gbuffers
        if (pipeline.isShadowPassActive()) {
            setTerrainActiveForShadow(shaderName, modelView, projection, pipeline);
            return;
        }

        if (!pipeline.isInLevelRender()) return;

        String cleanName = shaderName.contains(":") ?
                shaderName.substring(shaderName.indexOf(':') + 1) : shaderName;

        GbuffersProgram.Type type = shaderNameToType.get(cleanName);
        if (type == null) return;

        GbuffersProgram program = pipeline.getGbuffersProgram(type);
        if (program == null || !program.isCompiled()) return;

        // Drain GL errors
        while (GL11.glGetError() != 0) { /* drain */ }

        // Cache camera matrices
        modelView.get(terrainBaseModelView);
        projection.get(terrainProjection);
        terrainGbuffers = program;
        terrainGbuffersType = type;
        terrainUsingShadowProgram = false;

        // Also cache as frame-constant camera view for entity draws
        System.arraycopy(terrainBaseModelView, 0, frameCameraView, 0, 16);
        System.arraycopy(terrainProjection, 0, frameCameraProjection, 0, 16);
        hasFrameCameraView = true;

        // Note: With bobHurt/bobView redirected (cancelled when shaders active),
        // terrainBaseModelView = PoseStack = just camera rotation (no bobbing).
        // This matches cleanCameraView, ensuring perfect depth buffer consistency.

        // Briefly bind our program to set frame-constant uniforms
        int mcProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        program.bind();

        // Ensure scene FBO is bound — MC's RenderType.setupRenderState() may have
        // re-bound the original main render target FBO (bypassing our frameBufferId swap).
        FramebufferManager fbm = pipeline.getFramebufferManager();
        int currentFbo = GL11.glGetInteger(GL30.GL_FRAMEBUFFER_BINDING);
        if (currentFbo != fbm.getSceneFbo()) {
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fbm.getSceneFbo());
        }

        // Before translucent rendering: copy depth buffer to depthtex1 (opaque-only depth).
        // Composite passes detect water/translucent blocks by comparing depthtex0 (with translucent)
        // vs depthtex1 (opaque only): z1 > z0 means a translucent surface is in front.
        if (type == GbuffersProgram.Type.WATER) {
            fbm.copyDepthToOpaque();
        }

        // Set MRT drawBuffers based on the program's DRAWBUFFERS directive.
        // E.g., DRAWBUFFERS:0361 → {ATTACHMENT0, ATTACHMENT3, ATTACHMENT6, ATTACHMENT1}
        GL20.glDrawBuffers(program.getGlDrawBuffers());

        // Set frame-constant uniforms (these persist across bind/unbind cycles)
        pipeline.applyFrameDataToProgram(program);

        // Set Iris-style frame-constant matrices.
        // gbufferModelView = camera view WITHOUT bobbing (Iris convention).
        // Using the clean matrix prevents shadow/VL oscillation with walking.
        // Per-chunk offset is applied via mccs_ModelViewMatrix (gl_ModelViewMatrix) in swapForTerrainDraw().
        float[] irisModelView = hasCleanCameraView ? cleanCameraView : terrainBaseModelView;
        float[] baseMvp = new float[16];
        multiplyMatrix4(terrainProjection, irisModelView, baseMvp);
        program.setIrisMatrices(irisModelView, terrainProjection, baseMvp);

        // Set inverse matrices (gbufferModelViewInverse, gbufferProjectionInverse).
        invertMatrix4(irisModelView, mvInverseBuffer);
        invertMatrix4(terrainProjection, projInverseBuffer);
        program.setInverseMatrices(mvInverseBuffer, projInverseBuffer);

        // Set texture matrices (GLSL 130 gl_TextureMatrix compatibility)
        program.setTextureMatrix(0, IDENTITY_MATRIX);
        program.setTextureMatrix(1, LIGHTMAP_TEXTURE_MATRIX);

        // Set normal matrix from camera view matrix (same for all chunks, includes bobbing)
        program.setNormalMatrix(computeNormalMatrix(terrainBaseModelView));

        program.bindSamplerUnitsForMcRendering();
        bindMcTextures();
        bindShadowTextures(pipeline);

        // Restore MC's program so per-chunk CHUNK_OFFSET upload targets MC's program
        GL20.glUseProgram(mcProgram);

        terrainActive = true;
        terrainDrawSwapped = false;

        if (terrainLogCount < 6) {
            int glErr = GL11.glGetError();
            LOGGER.info("[MCCS] Terrain active: {} → {} (program={}, reordered={}, glErr={})",
                    cleanName, type.getFileName(), program.getProgramId(),
                    hasReorderedCamera, glErr == 0 ? "none" : "0x" + Integer.toHexString(glErr));
            if (hasReorderedCamera) {
                // Log matrix comparison: bobbed vs reordered
                LOGGER.info("[MCCS] Bobbed base[0..3]={},{},{},{} | Reordered[0..3]={},{},{},{}",
                        terrainBaseModelView[0], terrainBaseModelView[1],
                        terrainBaseModelView[2], terrainBaseModelView[3],
                        reorderedCameraView[0], reorderedCameraView[1],
                        reorderedCameraView[2], reorderedCameraView[3]);
            }
            terrainLogCount++;
        }
    }

    /**
     * Set up terrain rendering for the shadow pass using the shadow program.
     *
     * The shadow.vsh does:
     *   position = shadowModelViewInverse * shadowProjectionInverse * ftransform()
     *   gl_Position = shadowProjection * shadowModelView * position
     *   [apply distortion]
     *
     * So gl_ModelViewMatrix = shadowModelView * translate(chunkOffset)
     * and gl_ProjectionMatrix = shadowProjection.
     */
    private void setTerrainActiveForShadow(String shaderName, Matrix4f modelView, Matrix4f projection,
                                            ShaderPipeline pipeline) {
        ShadowProgram shadow = pipeline.getShadowProgram();
        if (shadow == null || !shadow.isCompiled()) return;

        while (GL11.glGetError() != 0) { /* drain */ }

        // Cache shadow matrices from PoseStack (shadowModelView) and projection (shadowProjection)
        modelView.get(terrainBaseModelView);
        projection.get(terrainProjection);
        shadowPassProgram = shadow;
        terrainUsingShadowProgram = true;

        int mcProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        shadow.bind();

        // Ensure shadow FBO is bound
        FramebufferManager fbm = pipeline.getFramebufferManager();
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fbm.getShadowFbo());
        GL20.glDrawBuffers(new int[]{GL30.GL_COLOR_ATTACHMENT0, GL30.GL_COLOR_ATTACHMENT1});

        // Set frame data uniforms (camera position, sun position, time, etc.)
        pipeline.applyFrameDataToProgram(shadow);

        // Set shadow matrices (shadow.vsh uses these directly for position transform)
        shadow.setShadowMatrices(
                pipeline.getShadowModelViewMatrix(),
                pipeline.getShadowProjectionMatrix());
        shadow.setShadowInverseMatrices(
                pipeline.getShadowModelViewInverse(),
                pipeline.getShadowProjectionInverse());

        // Set shadow-specific uniforms
        shadow.setShadowUniforms(0, 0, 0);

        // gbufferModelView = camera view matrix WITHOUT bobbing (used for light direction).
        // Prefer clean matrix, fall back to pipeline's captured data.
        float[] cameraView = hasCleanCameraView ? cleanCameraView : pipeline.getCapturedModelView();
        float[] cameraProj = pipeline.getCapturedProjection();
        boolean hasCameraData = cameraView[0] != 0 || cameraView[5] != 0;
        if (hasCameraData) {
            float[] cameraMvp = new float[16];
            multiplyMatrix4(cameraProj, cameraView, cameraMvp);
            shadow.setIrisMatrices(cameraView, cameraProj, cameraMvp);
            invertMatrix4(cameraView, mvInverseBuffer);
            invertMatrix4(cameraProj, projInverseBuffer);
            shadow.setInverseMatrices(mvInverseBuffer, projInverseBuffer);
        }

        // Set texture matrices
        shadow.setTextureMatrix(0, IDENTITY_MATRIX);
        shadow.setTextureMatrix(1, LIGHTMAP_TEXTURE_MATRIX);

        shadow.setNormalMatrix(computeNormalMatrix(terrainBaseModelView));

        shadow.bindSamplerUnits();
        bindMcTextures();

        GL20.glUseProgram(mcProgram);

        terrainActive = true;
        terrainDrawSwapped = false;

        if (terrainLogCount < 3) {
            LOGGER.info("[MCCS] Shadow terrain active: {} (shadow program={})",
                    shaderName, shadow.getProgramId());
        }
    }

    /**
     * Called from LevelRendererTerrainMixin BEFORE ShaderInstance.clear() in renderChunkLayer.
     * Restores MRT drawBuffers and clears terrain state.
     */
    public void clearTerrainActive() {
        if (!terrainActive) return;

        terrainActive = false;
        terrainGbuffers = null;
        terrainGbuffersType = null;
        shadowPassProgram = null;
        terrainUsingShadowProgram = false;
        terrainDrawSwapped = false;

        // Reset to single draw buffer to prevent non-intercepted MC rendering
        // from writing undefined values to colortex1+.
        GL20.glDrawBuffers(new int[]{ GL30.GL_COLOR_ATTACHMENT0 });
    }

    /**
     * Check if terrain rendering is active (inside a renderChunkLayer with mapped gbuffers).
     */
    public boolean isTerrainActive() {
        return terrainActive;
    }

    /**
     * Called from VertexBufferMixin at HEAD of draw() during terrain rendering.
     *
     * Reads the chunk offset from MC's CHUNK_OFFSET uniform (which MC just uploaded
     * to MC's program), swaps to our gbuffers program, and sets per-chunk matrices
     * (modelView = cameraView * translate(chunkOffset), and MVP).
     *
     * Frame-constant uniforms were already set in setTerrainActive() and persist
     * on our program across bind/unbind cycles.
     */
    public void swapForTerrainDraw() {
        if (!terrainActive) return;
        if (!terrainUsingShadowProgram && terrainGbuffers == null) return;
        if (terrainUsingShadowProgram && shadowPassProgram == null) return;

        // Read chunk offset from MC's ShaderInstance CHUNK_OFFSET uniform
        float chunkX = 0, chunkY = 0, chunkZ = 0;
        ShaderInstance mcShader = RenderSystem.getShader();
        if (mcShader != null && mcShader.CHUNK_OFFSET != null) {
            java.nio.FloatBuffer fb = mcShader.CHUNK_OFFSET.getFloatBuffer();
            chunkX = fb.get(0);
            chunkY = fb.get(1);
            chunkZ = fb.get(2);
        }

        // Save MC's program
        terrainSavedMcProgramId = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);

        ShaderPackManager mgr2 = ShaderPackManager.getInstance();
        FramebufferManager fbm2 = mgr2.getFramebufferManager();

        if (terrainUsingShadowProgram) {
            // === Shadow pass: bind shadow program ===
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fbm2.getShadowFbo());
            GL20.glDrawBuffers(new int[]{GL30.GL_COLOR_ATTACHMENT0, GL30.GL_COLOR_ATTACHMENT1});

            shadowPassProgram.bind();
            bindMcTextures();
            // Set default at_tangent for shadow pass too (shadow.vsh may use it)
            GL20.glVertexAttrib4f(13, 1.0f, 0.0f, 0.0f, 1.0f);
            GL20.glVertexAttrib4f(12, 0.0f, 0.0f, 0.0f, 0.0f);
            GL20.glVertexAttrib4f(11, 0.0f, -1.0f, 0.0f, 0.0f);
        } else {
            // === Normal pass: bind gbuffers program ===
            int sceneFbo = fbm2.getSceneFbo();
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, sceneFbo);
            // Set MRT drawBuffers based on the program's DRAWBUFFERS directive.
            GL20.glDrawBuffers(terrainGbuffers.getGlDrawBuffers());

            terrainGbuffers.bind();
            bindMcTextures();

            // Set default values for custom vertex attributes (mc_Entity, mc_midTexCoord, at_tangent).
            // WATER type gets mc_Entity=8 for water block identification in shader pack.
            setDefaultVertexAttributes(terrainGbuffersType);

            // Handle blend state for MRT rendering.
            // For WATER: enable per-draw-buffer blending — alpha blend on draw buffer 0
            // (colortex0) for water transparency, but disable blend on other MRT attachments
            // so normals/specular/markers aren't corrupted.
            // For other types: fully disable blend (opaque geometry, no blending needed).
            terrainSavedBlendEnabled = GL11.glIsEnabled(GL11.GL_BLEND);
            if (terrainGbuffersType == GbuffersProgram.Type.WATER) {
                if (!terrainSavedBlendEnabled) {
                    GL11.glEnable(GL11.GL_BLEND);
                }
                // Per-draw-buffer blend (GL 4.0+):
                // Buffer 0 (colortex0): normal alpha blending for water transparency
                GL40.glBlendFunci(0, GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
                // Buffers 1+ (colortex1+): ONE,ZERO = replace (no blending), preserves marker data
                int numDrawBuffers = terrainGbuffers.getDrawBufferIndices().length;
                for (int db = 1; db < numDrawBuffers; db++) {
                    GL40.glBlendFunci(db, GL11.GL_ONE, GL11.GL_ZERO);
                }
                terrainUsingPerBufferBlend = true;
            } else {
                if (terrainSavedBlendEnabled) {
                    GL11.glDisable(GL11.GL_BLEND);
                }
                terrainUsingPerBufferBlend = false;
            }
        }

        // Compute per-chunk modelView: baseModelView * translate(chunkOffset)
        // Use vanilla terrainBaseModelView (includes bobbing) for compat matrices.
        // Iris matrices (gbufferModelView) use the clean camera separately.
        float[] baseMV = terrainBaseModelView;
        System.arraycopy(baseMV, 0, terrainPerChunkMV, 0, 16);
        terrainPerChunkMV[12] += baseMV[0] * chunkX
                + baseMV[4] * chunkY + baseMV[8] * chunkZ;
        terrainPerChunkMV[13] += baseMV[1] * chunkX
                + baseMV[5] * chunkY + baseMV[9] * chunkZ;
        terrainPerChunkMV[14] += baseMV[2] * chunkX
                + baseMV[6] * chunkY + baseMV[10] * chunkZ;
        terrainPerChunkMV[15] += baseMV[3] * chunkX
                + baseMV[7] * chunkY + baseMV[11] * chunkZ;

        // Compute MVP = projection * perChunkModelView
        multiplyMatrix4(terrainProjection, terrainPerChunkMV, terrainMvpBuffer);

        // Upload per-chunk compat matrices (gl_ModelViewMatrix = per-chunk MV)
        if (terrainUsingShadowProgram) {
            shadowPassProgram.setCompatMatrices(terrainPerChunkMV, terrainProjection, terrainMvpBuffer);
        } else {
            terrainGbuffers.setCompatMatrices(terrainPerChunkMV, terrainProjection, terrainMvpBuffer);
        }

        terrainDrawSwapped = true;

        if (terrainLogCount < 3) {
            int pid = terrainUsingShadowProgram ? shadowPassProgram.getProgramId() : terrainGbuffers.getProgramId();
            LOGGER.info("[MCCS] {} draw: chunkOffset=({},{},{}), program={}",
                    terrainUsingShadowProgram ? "Shadow terrain" : "Terrain",
                    chunkX, chunkY, chunkZ, pid);
            terrainLogCount++;
        }
    }

    /**
     * Called from VertexBufferMixin at RETURN of draw() during terrain rendering.
     * Restores MC's program so the next chunk's CHUNK_OFFSET upload targets MC's program.
     */
    public void restoreAfterTerrainDraw() {
        if (!terrainDrawSwapped) return;

        // Restore MC's program
        GL20.glUseProgram(terrainSavedMcProgramId);
        terrainSavedMcProgramId = 0;
        terrainDrawSwapped = false;

        // Restore blend state that was saved during swapForTerrainDraw()
        if (terrainUsingPerBufferBlend) {
            // Reset per-draw-buffer blend functions to default (global blend applies uniformly)
            GL40.glBlendFunci(0, GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
            // Restore global blend state
            if (!terrainSavedBlendEnabled) {
                GL11.glDisable(GL11.GL_BLEND);
            }
            terrainUsingPerBufferBlend = false;
        } else if (terrainSavedBlendEnabled) {
            GL11.glEnable(GL11.GL_BLEND);
        }
        terrainSavedBlendEnabled = false;
    }

    // ========== Common state queries ==========

    /**
     * Check if a gbuffers program is currently active (entity/sky path via _drawWithShader).
     */
    public boolean isGbuffersActive() {
        return activeGbuffers != null;
    }

    /**
     * Get the frame-constant camera view matrix captured from setTerrainActive().
     * Returns null if not yet captured this frame.
     */
    public float[] getFrameCameraView() { return hasFrameCameraView ? frameCameraView : null; }

    /**
     * Get the frame-constant camera projection matrix captured from setTerrainActive().
     * Returns null if not yet captured this frame.
     */
    public float[] getFrameCameraProjection() { return hasFrameCameraView ? frameCameraProjection : null; }

    /**
     * Capture the clean camera matrix BEFORE view bobbing is applied.
     * Called from GameRendererMixin before bobHurt()/bobView().
     * This matches Iris behavior: gbufferModelView and sunPosition use the
     * camera rotation without bobbing, preventing oscillation with walking.
     */
    public void captureCleanCameraMatrix(Matrix4f pose) {
        pose.get(cleanCameraView);
        hasCleanCameraView = true;
    }

    /**
     * Get the clean (non-bobbed) camera view matrix.
     * Returns null if not yet captured this frame.
     */
    public float[] getCleanCameraView() { return hasCleanCameraView ? cleanCameraView : null; }

    /**
     * Reset log counters (call on shader pack reload).
     */
    public void resetLogCounter() {
        loggedApplyCount = 0;
        terrainLogCount = 0;
        hasFrameCameraView = false;
        hasCleanCameraView = false;
        hasReorderedCamera = false;
        hasDebobMatrix = false;
        renderPhase = RenderPhase.NONE;
    }

    /**
     * Set the current render phase. Used by LevelRendererMixin to signal
     * when sky rendering is active, so position_color → SKY_BASIC instead of BASIC.
     */
    public void setRenderPhase(RenderPhase phase) {
        this.renderPhase = phase;
    }

    /**
     * Bind the textures that MC stored via RenderSystem.setShaderTexture().
     * Since we cancel ShaderInstance.apply(), MC's internal texture binding doesn't run.
     * We must manually bind the textures MC intended to use for this draw call.
     *
     * MC texture units:
     *   0 = block/entity texture atlas (Sampler0)
     *   1 = overlay texture (Sampler1, used for entity damage overlay)
     *   2 = lightmap texture (Sampler2)
     */
    private static void bindMcTextures() {
        for (int unit = 0; unit < 3; unit++) {
            int texId = RenderSystem.getShaderTexture(unit);
            if (texId != 0) {
                GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit);
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, texId);
            }
        }

        // Reset active texture to unit 0 for MC compatibility
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
    }

    /**
     * Bind shadow textures from the shadow pass to their expected texture units.
     * Required because gbuffers shaders may sample shadow maps (for real-time shadows).
     * shadowtex0 is typically sampler2DShadow (depth comparison) — it MUST reference
     * a depth texture, not a color texture, or macOS Metal validation fails.
     */
    private static void bindShadowTextures(ShaderPipeline pipeline) {
        FramebufferManager fbm = pipeline.getFramebufferManager();
        if (fbm == null) return;

        // Bind shadowTex0 for BOTH shadowtex0 and shadowtex1.
        // We don't have a separate opaque-only shadow pass, so both use the same depth.
        // shadowTex0 has GL_COMPARE_REF_TO_TEXTURE matching sampler2DShadow declarations.
        fbm.bindShadowTexture(0, 23);
        fbm.bindShadowTexture(0, 24);  // shadowtex1 = same as shadowtex0
        // shadowcolor0/1 → units 25/26 (color textures)
        fbm.bindShadowColor(0, 25);
        fbm.bindShadowColor(1, 26);

        // Reset active texture to unit 0
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
    }

    /**
     * Extract the upper-left 3x3 of a column-major 4x4 matrix as a 3x3 normal matrix.
     * For orthogonal matrices (pure rotation, no scaling), this equals
     * transpose(inverse(upper-left 3x3)) — the correct normal transformation.
     */
    private float[] computeNormalMatrix(float[] mv) {
        normalMatrixBuffer[0] = mv[0]; normalMatrixBuffer[1] = mv[1]; normalMatrixBuffer[2] = mv[2];
        normalMatrixBuffer[3] = mv[4]; normalMatrixBuffer[4] = mv[5]; normalMatrixBuffer[5] = mv[6];
        normalMatrixBuffer[6] = mv[8]; normalMatrixBuffer[7] = mv[9]; normalMatrixBuffer[8] = mv[10];
        return normalMatrixBuffer;
    }

    /**
     * Set default values for custom vertex attributes that aren't in MC's vertex buffers.
     *
     * Shader packs (Complementary, BSL, etc.) expect these Iris/OptiFine attributes:
     *   mc_Entity (loc 11)     — block ID for material detection (water=8, leaves=18, etc.)
     *   mc_midTexCoord (loc 12) — quad center texture coordinate
     *   at_tangent (loc 13)    — tangent vector for TBN normal mapping
     *
     * Without these, at_tangent=(0,0,0) causes normalize(cross(vec3(0),N)) → NaN → black,
     * and mc_Entity=0 means no block type matches → water/foliage effects disabled.
     *
     * When vertex attribute arrays are disabled, glVertexAttrib sets the constant value
     * used for ALL vertices in subsequent draw calls.
     *
     * @param type the gbuffers type (WATER gets mc_Entity=8, others get 0)
     */
    private static void setDefaultVertexAttributes(GbuffersProgram.Type type) {
        // at_tangent: (1, 0, 0, 1) = tangent along +X, positive handedness.
        // Prevents NaN from normalize(cross(vec3(0), normal)) in TBN computation.
        GL20.glVertexAttrib4f(13, 1.0f, 0.0f, 0.0f, 1.0f);

        // mc_midTexCoord: (0, 0, 0, 0) = neutral default.
        // Used for foliage waving direction and parallax; zero is safe (no waving).
        GL20.glVertexAttrib4f(12, 0.0f, 0.0f, 0.0f, 0.0f);

        // mc_Entity: block type ID for material identification.
        // WATER type gets mc_Entity.x=8 so shader pack recognizes water blocks.
        // Other types get 0 (no specific block behavior).
        float entityId = (type == GbuffersProgram.Type.WATER) ? 8.0f : 0.0f;
        GL20.glVertexAttrib4f(11, entityId, -1.0f, 0.0f, 0.0f);
    }

    private static float[] matrixToArray(Matrix4f matrix) {
        float[] arr = new float[16];
        matrix.get(arr);
        return arr;
    }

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
     * Compute the inverse of a column-major 4x4 matrix using cofactor expansion.
     * If the matrix is singular (determinant ~0), dst is set to identity.
     *
     * @param src 16-element column-major source matrix
     * @param dst 16-element column-major destination (may be same array as src)
     */
    private static void invertMatrix4(float[] src, float[] dst) {
        // Column-major: element [col][row] = src[col*4 + row]
        float a00 = src[0], a01 = src[1], a02 = src[2], a03 = src[3];
        float a10 = src[4], a11 = src[5], a12 = src[6], a13 = src[7];
        float a20 = src[8], a21 = src[9], a22 = src[10], a23 = src[11];
        float a30 = src[12], a31 = src[13], a32 = src[14], a33 = src[15];

        float b00 = a00 * a11 - a01 * a10;
        float b01 = a00 * a12 - a02 * a10;
        float b02 = a00 * a13 - a03 * a10;
        float b03 = a01 * a12 - a02 * a11;
        float b04 = a01 * a13 - a03 * a11;
        float b05 = a02 * a13 - a03 * a12;
        float b06 = a20 * a31 - a21 * a30;
        float b07 = a20 * a32 - a22 * a30;
        float b08 = a20 * a33 - a23 * a30;
        float b09 = a21 * a32 - a22 * a31;
        float b10 = a21 * a33 - a23 * a31;
        float b11 = a22 * a33 - a23 * a32;

        float det = b00 * b11 - b01 * b10 + b02 * b09 + b03 * b08 - b04 * b07 + b05 * b06;

        if (Math.abs(det) < 1e-10f) {
            // Singular matrix — fall back to identity
            System.arraycopy(IDENTITY_MATRIX, 0, dst, 0, 16);
            return;
        }

        float invDet = 1.0f / det;

        dst[0]  = ( a11 * b11 - a12 * b10 + a13 * b09) * invDet;
        dst[1]  = (-a01 * b11 + a02 * b10 - a03 * b09) * invDet;
        dst[2]  = ( a31 * b05 - a32 * b04 + a33 * b03) * invDet;
        dst[3]  = (-a21 * b05 + a22 * b04 - a23 * b03) * invDet;
        dst[4]  = (-a10 * b11 + a12 * b08 - a13 * b07) * invDet;
        dst[5]  = ( a00 * b11 - a02 * b08 + a03 * b07) * invDet;
        dst[6]  = (-a30 * b05 + a32 * b02 - a33 * b01) * invDet;
        dst[7]  = ( a20 * b05 - a22 * b02 + a23 * b01) * invDet;
        dst[8]  = ( a10 * b10 - a11 * b08 + a13 * b06) * invDet;
        dst[9]  = (-a00 * b10 + a01 * b08 - a03 * b06) * invDet;
        dst[10] = ( a30 * b04 - a31 * b02 + a33 * b00) * invDet;
        dst[11] = (-a20 * b04 + a21 * b02 - a23 * b00) * invDet;
        dst[12] = (-a10 * b09 + a11 * b07 - a12 * b06) * invDet;
        dst[13] = ( a00 * b09 - a01 * b07 + a02 * b06) * invDet;
        dst[14] = (-a30 * b03 + a31 * b01 - a32 * b00) * invDet;
        dst[15] = ( a20 * b03 - a21 * b01 + a22 * b00) * invDet;
    }
}
