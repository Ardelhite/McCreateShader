package com.imperialarchitects.mccreateshader.ctm;

import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;

import java.util.Arrays;

/**
 * Transforms BakedQuad vertex data to use a different texture sprite.
 * This is the core mechanism for CTM: when a connected texture match is found,
 * the original quad's UV coordinates are remapped to the replacement tile's
 * region in the texture atlas.
 *
 * BakedQuad vertex format (vanilla): 8 ints per vertex, 4 vertices per quad = 32 ints
 *   [0] x (float bits)
 *   [1] y (float bits)
 *   [2] z (float bits)
 *   [3] color (ABGR packed)
 *   [4] u (float bits)
 *   [5] v (float bits)
 *   [6] packed light (block << 4 | sky << 20)
 *   [7] normal (packed 3x byte + padding)
 */
public final class CtmQuadTransformer {

    private static final int INTS_PER_VERTEX = 8;
    private static final int UV_OFFSET_U = 4;
    private static final int UV_OFFSET_V = 5;

    private CtmQuadTransformer() {}

    /**
     * Create a new BakedQuad with the texture replaced by the given sprite.
     * The UV coordinates are remapped from the original sprite's atlas region
     * to the replacement sprite's atlas region.
     *
     * @param original the original BakedQuad
     * @param originalSprite the original sprite (for reverse UV mapping)
     * @param replacementSprite the replacement sprite (CTM tile)
     * @return a new BakedQuad with remapped UVs
     */
    public static BakedQuad retexture(BakedQuad original,
                                       TextureAtlasSprite originalSprite,
                                       TextureAtlasSprite replacementSprite) {
        if (originalSprite == replacementSprite) return original;

        int[] vertices = original.getVertices().clone();

        // For each of the 4 vertices, remap UV coordinates
        for (int v = 0; v < 4; v++) {
            int base = v * INTS_PER_VERTEX;

            float u = Float.intBitsToFloat(vertices[base + UV_OFFSET_U]);
            float vCoord = Float.intBitsToFloat(vertices[base + UV_OFFSET_V]);

            // Convert atlas UV back to normalized [0,1] relative to original sprite
            float normalizedU = originalSprite.contents().width() > 0
                    ? (u - originalSprite.getU0()) / (originalSprite.getU1() - originalSprite.getU0())
                    : 0.0f;
            float normalizedV = originalSprite.contents().height() > 0
                    ? (vCoord - originalSprite.getV0()) / (originalSprite.getV1() - originalSprite.getV0())
                    : 0.0f;

            // Clamp to [0,1] to handle floating point imprecision
            normalizedU = Math.max(0.0f, Math.min(1.0f, normalizedU));
            normalizedV = Math.max(0.0f, Math.min(1.0f, normalizedV));

            // Map to replacement sprite's atlas region
            float newU = replacementSprite.getU0()
                    + normalizedU * (replacementSprite.getU1() - replacementSprite.getU0());
            float newV = replacementSprite.getV0()
                    + normalizedV * (replacementSprite.getV1() - replacementSprite.getV0());

            vertices[base + UV_OFFSET_U] = Float.floatToRawIntBits(newU);
            vertices[base + UV_OFFSET_V] = Float.floatToRawIntBits(newV);
        }

        return new BakedQuad(vertices, original.getTintIndex(),
                original.getDirection(), replacementSprite, original.isShade());
    }

    /**
     * Create a BakedQuad with specific UV coordinates within a sprite.
     * Used for overlay rendering where the overlay quad needs specific sub-region UVs.
     *
     * @param original the original BakedQuad (used for position/normal data)
     * @param sprite the overlay sprite
     * @param subU0 sub-region U start [0,1]
     * @param subV0 sub-region V start [0,1]
     * @param subU1 sub-region U end [0,1]
     * @param subV1 sub-region V end [0,1]
     * @return a new BakedQuad with the overlay UVs
     */
    public static BakedQuad createOverlayQuad(BakedQuad original, TextureAtlasSprite sprite,
                                                float subU0, float subV0,
                                                float subU1, float subV1) {
        int[] vertices = original.getVertices().clone();

        // Map the 4 corners to the sub-region
        float atlasU0 = sprite.getU0() + subU0 * (sprite.getU1() - sprite.getU0());
        float atlasV0 = sprite.getV0() + subV0 * (sprite.getV1() - sprite.getV0());
        float atlasU1 = sprite.getU0() + subU1 * (sprite.getU1() - sprite.getU0());
        float atlasV1 = sprite.getV0() + subV1 * (sprite.getV1() - sprite.getV0());

        // Determine UV corners from original quad
        for (int v = 0; v < 4; v++) {
            int base = v * INTS_PER_VERTEX;
            float origU = Float.intBitsToFloat(vertices[base + UV_OFFSET_U]);
            float origV = Float.intBitsToFloat(vertices[base + UV_OFFSET_V]);

            // Use normalized position within original quad to determine corner
            // Simple approach: map min/max UV to new UV range
            float normU = (v == 0 || v == 3) ? 0.0f : 1.0f; // approximate
            float normV = (v == 0 || v == 1) ? 0.0f : 1.0f;

            float newU = atlasU0 + normU * (atlasU1 - atlasU0);
            float newV = atlasV0 + normV * (atlasV1 - atlasV0);

            vertices[base + UV_OFFSET_U] = Float.floatToRawIntBits(newU);
            vertices[base + UV_OFFSET_V] = Float.floatToRawIntBits(newV);
        }

        return new BakedQuad(vertices, original.getTintIndex(),
                original.getDirection(), sprite, original.isShade());
    }

    /**
     * Check if two quads have identical vertex data (for deduplication).
     */
    public static boolean quadsEqual(BakedQuad a, BakedQuad b) {
        return a.getTintIndex() == b.getTintIndex()
                && a.getDirection() == b.getDirection()
                && a.isShade() == b.isShade()
                && Arrays.equals(a.getVertices(), b.getVertices());
    }
}
