package com.imperialarchitects.mccreateshader.ctm.methods;

import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Interface for CTM (Connected Texture Method) implementations.
 * Each method determines which tile index to use based on neighboring blocks.
 */
public interface CtmMethod {

    /**
     * @return the method identifier (e.g., "ctm", "horizontal", "vertical")
     */
    String getId();

    /**
     * @return the expected number of tiles for this method
     */
    int getExpectedTileCount();

    /**
     * Determine which tile index should be used for the given face.
     *
     * @param world block access for neighbor queries
     * @param pos position of the block being rendered
     * @param state the block state being rendered
     * @param face the face direction being rendered
     * @param tiles available tile sprites for this CTM definition
     * @return the index into the tiles array, or -1 if no CTM applies
     */
    int getTileIndex(BlockGetter world, BlockPos pos, BlockState state,
                     Direction face, TextureAtlasSprite[] tiles);

    /**
     * Check if a neighboring block connects for CTM purposes.
     * Default implementation: same block type.
     */
    default boolean connects(BlockGetter world, BlockPos pos, BlockPos neighbor,
                             BlockState state, Direction face) {
        BlockState neighborState = world.getBlockState(neighbor);
        return state.getBlock() == neighborState.getBlock();
    }
}
