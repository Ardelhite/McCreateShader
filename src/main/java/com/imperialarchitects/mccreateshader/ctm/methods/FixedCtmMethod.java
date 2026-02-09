package com.imperialarchitects.mccreateshader.ctm.methods;

import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Fixed CTM method — always uses a single replacement tile.
 * Uses 1 tile. Useful for replacing a block's texture entirely.
 */
public final class FixedCtmMethod implements CtmMethod {

    @Override
    public String getId() { return "fixed"; }

    @Override
    public int getExpectedTileCount() { return 1; }

    @Override
    public int getTileIndex(BlockGetter world, BlockPos pos, BlockState state,
                            Direction face, TextureAtlasSprite[] tiles) {
        return 0;
    }
}
