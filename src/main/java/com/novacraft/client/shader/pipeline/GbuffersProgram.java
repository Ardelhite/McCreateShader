package com.novacraft.client.shader.pipeline;

import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;

/**
 * Represents a gbuffers shader program.
 * Gbuffers programs render scene geometry into the G-buffer FBOs:
 *
 * Standard programs (loaded from shader pack):
 *   gbuffers_basic        - Solid shapes without textures (leash, etc.)
 *   gbuffers_textured     - Particles, weather
 *   gbuffers_textured_lit - Lit particles
 *   gbuffers_terrain      - Opaque terrain blocks
 *   gbuffers_water        - Translucent terrain (water, ice, stained glass)
 *   gbuffers_entities     - Entities
 *   gbuffers_block        - Block entities
 *   gbuffers_hand         - First-person hand
 *   gbuffers_hand_water   - Translucent items in hand
 *   gbuffers_skybasic     - Sky (void)
 *   gbuffers_skytextured  - Sun, moon
 *   gbuffers_clouds       - Clouds
 *   gbuffers_weather      - Rain, snow
 *   gbuffers_armor_glint  - Enchantment glint
 *
 * Fallback chain (if a program is not found in the pack):
 *   gbuffers_hand_water   → gbuffers_water    → gbuffers_textured_lit
 *   gbuffers_weather      → gbuffers_textured_lit
 *   gbuffers_entities     → gbuffers_textured_lit
 *   gbuffers_block        → gbuffers_terrain
 *   gbuffers_terrain      → gbuffers_textured_lit
 *   gbuffers_textured_lit → gbuffers_textured → gbuffers_basic
 *   gbuffers_skybasic     → gbuffers_basic
 *   gbuffers_skytextured  → gbuffers_textured
 *   gbuffers_clouds       → gbuffers_textured
 *   gbuffers_armor_glint  → gbuffers_textured
 */
public final class GbuffersProgram extends ShaderPass {

    /**
     * Minecraft vertex format types.
     * Determines attribute location binding to match MC's vertex buffer layout.
     *
     * MC uses sequential attribute indices based on element order in VertexFormat.
     * We must match these indices so our gbuffers programs receive correct vertex data.
     */
    public enum McVertexFormat {
        /** DefaultVertexFormat.BLOCK: Position=0, Color=1, UV0=2, UV2=3, Normal=4 */
        BLOCK,
        /** DefaultVertexFormat.NEW_ENTITY: Position=0, Color=1, UV0=2, Overlay=3, UV2=4, Normal=5 */
        ENTITY,
        /** Position=0, Color=1 */
        POSITION_COLOR,
        /** Position=0, UV0=1, Color=2 */
        POSITION_TEX_COLOR
    }

    /**
     * Standard gbuffers program types with fallback chains.
     */
    public enum Type {
        BASIC("gbuffers_basic", null),
        TEXTURED("gbuffers_textured", BASIC),
        TEXTURED_LIT("gbuffers_textured_lit", TEXTURED),
        TERRAIN("gbuffers_terrain", TEXTURED_LIT),
        WATER("gbuffers_water", TEXTURED_LIT),
        ENTITIES("gbuffers_entities", TEXTURED_LIT),
        BLOCK("gbuffers_block", TERRAIN),
        HAND("gbuffers_hand", TEXTURED_LIT),
        HAND_WATER("gbuffers_hand_water", WATER),
        SKY_BASIC("gbuffers_skybasic", BASIC),
        SKY_TEXTURED("gbuffers_skytextured", TEXTURED),
        CLOUDS("gbuffers_clouds", TEXTURED),
        WEATHER("gbuffers_weather", TEXTURED_LIT),
        ARMOR_GLINT("gbuffers_armor_glint", TEXTURED);

        private final String fileName;
        private final Type fallback;

        Type(String fileName, Type fallback) {
            this.fileName = fileName;
            this.fallback = fallback;
        }

        public String getFileName() { return fileName; }
        public Type getFallback() { return fallback; }

        /**
         * Get the Minecraft vertex format used for this gbuffers type.
         */
        public McVertexFormat getMcVertexFormat() {
            return switch (this) {
                case TERRAIN, WATER, BLOCK -> McVertexFormat.BLOCK;
                case ENTITIES, HAND, HAND_WATER, ARMOR_GLINT -> McVertexFormat.ENTITY;
                case BASIC, SKY_BASIC -> McVertexFormat.POSITION_COLOR;
                case TEXTURED, TEXTURED_LIT, SKY_TEXTURED, CLOUDS, WEATHER -> McVertexFormat.POSITION_TEX_COLOR;
            };
        }
    }

    private final Type type;
    private final boolean isFallback;

    /**
     * Which colortex indices this gbuffers program writes to, parsed from DRAWBUFFERS directive.
     * E.g., {0, 3, 6, 1} for DRAWBUFFERS:0361 means:
     *   fragment output 0 → colortex0, output 1 → colortex3, output 2 → colortex6, output 3 → colortex1
     * Default: {0, 1, 2, 3} (identity mapping).
     */
    private int[] drawBufferIndices = {0, 1, 2, 3};

    /** Cached GL_COLOR_ATTACHMENTx array for glDrawBuffers() (avoid per-draw allocation). */
    private int[] glDrawBuffers;

    public GbuffersProgram(Type type, boolean isFallback) {
        super(type.getFileName());
        this.type = type;
        this.isFallback = isFallback;
        updateGlDrawBuffers();
    }

    /**
     * Set draw buffer indices parsed from the fragment shader DRAWBUFFERS directive.
     */
    public void setDrawBufferIndices(int[] indices) {
        this.drawBufferIndices = indices;
        updateGlDrawBuffers();
    }

    private void updateGlDrawBuffers() {
        glDrawBuffers = new int[drawBufferIndices.length];
        for (int i = 0; i < drawBufferIndices.length; i++) {
            glDrawBuffers[i] = GL30.GL_COLOR_ATTACHMENT0 + drawBufferIndices[i];
        }
    }

    /**
     * Get the GL_COLOR_ATTACHMENTx array for glDrawBuffers().
     * Cached to avoid per-draw allocation.
     */
    public int[] getGlDrawBuffers() {
        return glDrawBuffers;
    }

    /**
     * Get the raw draw buffer indices (colortex indices).
     */
    public int[] getDrawBufferIndices() {
        return drawBufferIndices;
    }

    /**
     * Override attribute binding to match Minecraft's vertex format layout.
     * MC uses sequential attribute indices (0, 1, 2, ...) based on VertexFormat element order.
     */
    @Override
    protected void bindVertexAttributes(int programId) {
        McVertexFormat format = type.getMcVertexFormat();
        switch (format) {
            case BLOCK:
                // DefaultVertexFormat.BLOCK: Position, Color, UV0, UV2(lightmap), Normal
                GL20.glBindAttribLocation(programId, 0, "mccs_Vertex");
                GL20.glBindAttribLocation(programId, 1, "mccs_Color");
                GL20.glBindAttribLocation(programId, 2, "mccs_MultiTexCoord0");
                GL20.glBindAttribLocation(programId, 3, "mccs_MultiTexCoord1");
                GL20.glBindAttribLocation(programId, 4, "mccs_Normal");
                break;
            case ENTITY:
                // DefaultVertexFormat.NEW_ENTITY: Position, Color, UV0, Overlay, UV2(lightmap), Normal
                GL20.glBindAttribLocation(programId, 0, "mccs_Vertex");
                GL20.glBindAttribLocation(programId, 1, "mccs_Color");
                GL20.glBindAttribLocation(programId, 2, "mccs_MultiTexCoord0");
                // index 3 = overlay (no gbuffers mapping)
                GL20.glBindAttribLocation(programId, 4, "mccs_MultiTexCoord1");
                GL20.glBindAttribLocation(programId, 5, "mccs_Normal");
                break;
            case POSITION_COLOR:
                // Position, Color
                GL20.glBindAttribLocation(programId, 0, "mccs_Vertex");
                GL20.glBindAttribLocation(programId, 1, "mccs_Color");
                break;
            case POSITION_TEX_COLOR:
                // Position, UV0, Color (or Position, UV0, Color, UV2 for particles)
                GL20.glBindAttribLocation(programId, 0, "mccs_Vertex");
                GL20.glBindAttribLocation(programId, 1, "mccs_MultiTexCoord0");
                GL20.glBindAttribLocation(programId, 2, "mccs_Color");
                break;
        }

        // Standard Iris/OptiFine attribute names (always bind at fixed locations)
        GL20.glBindAttribLocation(programId, 11, "mc_Entity");
        GL20.glBindAttribLocation(programId, 12, "mc_midTexCoord");
        GL20.glBindAttribLocation(programId, 13, "at_tangent");
    }

    /**
     * Bind sampler uniforms for MC rendering context.
     * MC binds textures to specific units:
     *   GL_TEXTURE0 = block/entity texture atlas (Sampler0)
     *   GL_TEXTURE1 = overlay texture (Sampler1)
     *   GL_TEXTURE2 = lightmap texture (Sampler2)
     *
     * Our gbuffers shaders expect:
     *   gtexture/texture → unit 0 (matches MC)
     *   lightmap → unit 2 (override from default unit 1 to match MC's Sampler2)
     *
     * All other samplers (normals, specular, shadowtex, shadowcolor, colortex,
     * depthtex) are redirected to unit 0 so macOS Metal validation doesn't fail
     * due to samplers referencing unbound texture units.
     */
    public void bindSamplerUnitsForMcRendering() {
        // Active MC textures
        if (uTexture >= 0) GL20.glUniform1i(uTexture, 0);
        if (uLightmap >= 0) GL20.glUniform1i(uLightmap, 2);

        // Shadow textures: bind to their correct units (23-26).
        // The caller (ShaderBridge) physically binds shadow depth/color textures
        // to these units. shadowtex0 is often sampler2DShadow which REQUIRES a
        // depth texture — redirecting to unit 0 (color texture) fails on macOS Metal.
        for (int i = 0; i < uShadowtex.length; i++) {
            if (uShadowtex[i] >= 0) GL20.glUniform1i(uShadowtex[i], 23 + i);
        }
        for (int i = 0; i < uShadowcolor.length; i++) {
            if (uShadowcolor[i] >= 0) GL20.glUniform1i(uShadowcolor[i], 25 + i);
        }

        // Redirect other samplers to unit 0 (safe fallback for sampler2D types).
        // normals/specular ideally need dedicated PBR atlas textures, but we don't
        // have those yet. Redirecting to unit 0 (block atlas) causes grid-pattern
        // artifacts on water (block colors interpreted as normals), but it's less
        // disruptive than dummy textures which cause black borders on items.
        if (uNormals >= 0) GL20.glUniform1i(uNormals, 0);
        if (uSpecular >= 0) GL20.glUniform1i(uSpecular, 0);
        for (int i = 0; i < uColortex.length; i++) {
            if (uColortex[i] >= 0) GL20.glUniform1i(uColortex[i], 0);
        }
        for (int i = 0; i < uDepthtex.length; i++) {
            if (uDepthtex[i] >= 0) GL20.glUniform1i(uDepthtex[i], 0);
        }
    }

    public Type getType() { return type; }
    public boolean isFallback() { return isFallback; }
}
