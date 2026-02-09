package com.imperialarchitects.mccreateshader.shader.pipeline;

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
    }

    private final Type type;
    private final boolean isFallback;

    public GbuffersProgram(Type type, boolean isFallback) {
        super(type.getFileName());
        this.type = type;
        this.isFallback = isFallback;
    }

    public Type getType() { return type; }
    public boolean isFallback() { return isFallback; }
}
