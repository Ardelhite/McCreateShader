package com.imperialarchitects.mccreateshader.shader.bridge;

import com.imperialarchitects.mccreateshader.shader.ShaderPackManager;
import com.imperialarchitects.mccreateshader.shader.pipeline.GbuffersProgram;
import com.imperialarchitects.mccreateshader.shader.pipeline.ShaderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.logging.LogUtils;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL20;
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
public final class MccsShaderBridge {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final MccsShaderBridge INSTANCE = new MccsShaderBridge();

    /** Mapping from MC shader name → gbuffers program type. */
    private final Map<String, GbuffersProgram.Type> shaderNameToType = new HashMap<>();

    /** Currently active gbuffers program (set during apply, cleared during clear). */
    private GbuffersProgram activeGbuffers;

    /** Log counter for initial frames. */
    private int loggedApplyCount = 0;

    /**
     * Pending per-draw matrices captured from VertexBuffer.drawWithShader().
     * These contain per-chunk translation that RenderSystem matrices lack.
     */
    private final float[] pendingModelView = new float[16];
    private final float[] pendingProjection = new float[16];
    private boolean hasPendingMatrices = false;

    private MccsShaderBridge() {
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

    public static MccsShaderBridge getInstance() {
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
     * Try to apply a gbuffers replacement for the given MC shader.
     *
     * @param shaderName the MC shader name (e.g., "rendertype_solid")
     * @return true if a gbuffers program was applied (MC's apply should be cancelled)
     */
    public boolean tryApply(String shaderName) {
        ShaderPackManager manager = ShaderPackManager.getInstance();
        if (!manager.isShadersActive()) return false;

        ShaderPipeline pipeline = manager.getActivePipeline();
        if (!pipeline.isFrameActive()) return false;

        // Skip during shadow pass — let MC's default shaders handle depth rendering
        if (pipeline.isShadowPassActive()) return false;

        // Only intercept during level rendering (not GUI)
        if (!pipeline.isInLevelRender()) return false;

        // Strip namespace prefix if present
        String cleanName = shaderName.contains(":") ?
                shaderName.substring(shaderName.indexOf(':') + 1) : shaderName;

        GbuffersProgram.Type type = shaderNameToType.get(cleanName);
        if (type == null) return false;

        GbuffersProgram program = pipeline.getGbuffersProgram(type);
        if (program == null || !program.isCompiled()) return false;

        // Bind our gbuffers program
        program.bind();

        // Use per-draw matrices from VertexBuffer.drawWithShader() if available,
        // otherwise fall back to RenderSystem matrices.
        // Per-draw matrices include per-chunk translation that RenderSystem lacks.
        float[] modelView;
        float[] projection;
        if (hasPendingMatrices) {
            modelView = pendingModelView;
            projection = pendingProjection;
            hasPendingMatrices = false;
        } else {
            modelView = matrixToArray(RenderSystem.getModelViewMatrix());
            projection = matrixToArray(RenderSystem.getProjectionMatrix());
        }
        float[] mvp = new float[16];
        multiplyMatrix4(projection, modelView, mvp);
        program.setMatrices(modelView, projection, mvp);

        // Set frame data uniforms (camera, sun, time, weather, shadow matrices)
        pipeline.applyFrameDataToProgram(program);

        // Set sampler bindings for MC rendering context
        program.bindSamplerUnitsForMcRendering();

        // Bind the actual textures that MC stored via RenderSystem.setShaderTexture().
        // MC's ShaderInstance.apply() normally does this, but we cancelled it.
        // Without this, texture units would be empty (especially after shadow pass clear()).
        bindMcTextures();

        activeGbuffers = program;

        if (loggedApplyCount < 20) {
            LOGGER.info("[MCCS] Gbuffers apply: {} → {} (program={}, pendingMat={})",
                    cleanName, type.getFileName(), program.getProgramId(),
                    !hasPendingMatrices ? "used" : "fallback");
            loggedApplyCount++;
        }

        return true;
    }

    /**
     * Clear the active gbuffers program.
     *
     * @return true if a gbuffers program was active and cleared
     */
    public boolean tryClear() {
        if (activeGbuffers != null) {
            activeGbuffers.unbind();
            activeGbuffers = null;
            return true;
        }
        return false;
    }

    /**
     * Check if a gbuffers program is currently active.
     */
    public boolean isGbuffersActive() {
        return activeGbuffers != null;
    }

    /**
     * Reset log counter (call on shader pack reload).
     */
    public void resetLogCounter() {
        loggedApplyCount = 0;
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
}
