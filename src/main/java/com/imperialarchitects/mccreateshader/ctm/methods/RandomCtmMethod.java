package com.imperialarchitects.mccreateshader.ctm.methods;

import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Random CTM method — selects a random tile based on block position.
 * The random selection is deterministic (position-based hash) so the
 * same block always shows the same texture variant.
 */
public final class RandomCtmMethod implements CtmMethod {

    @Override
    public String getId() { return "random"; }

    @Override
    public int getExpectedTileCount() { return 0; } // variable

    @Override
    public int getTileIndex(BlockGetter world, BlockPos pos, BlockState state,
                            Direction face, TextureAtlasSprite[] tiles) {
        if (tiles.length == 0) return -1;

        // Position-based hash for deterministic random tile selection
        long hash = posHash(pos.getX(), pos.getY(), pos.getZ());
        int index = (int) (Math.abs(hash) % tiles.length);
        return index;
    }

    /**
     * Deterministic position hash. Same position always yields same value.
     */
    private static long posHash(int x, int y, int z) {
        long h = x * 3129871L ^ (long) z * 116129781L ^ (long) y;
        h = h * h * 42317861L + h * 11L;
        return h >> 16;
    }
}
