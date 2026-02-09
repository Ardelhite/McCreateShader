package com.imperialarchitects.mccreateshader.ctm.methods;

import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Repeat CTM method — tiles in a repeating grid pattern.
 *
 * The tiles are arranged in a rectangular grid (e.g., 2x2, 4x4)
 * and the block's position determines which tile to use based
 * on modular arithmetic.
 *
 * Default grid size: sqrt(tileCount) x sqrt(tileCount)
 * For non-square tile counts, treats as single-row repeat.
 */
public final class RepeatCtmMethod implements CtmMethod {

    @Override
    public String getId() { return "repeat"; }

    @Override
    public int getExpectedTileCount() { return 0; } // variable

    @Override
    public int getTileIndex(BlockGetter world, BlockPos pos, BlockState state,
                            Direction face, TextureAtlasSprite[] tiles) {
        if (tiles.length == 0) return -1;

        // Determine grid dimensions
        int gridW, gridH;
        int sqrtTiles = (int) Math.sqrt(tiles.length);
        if (sqrtTiles * sqrtTiles == tiles.length) {
            gridW = sqrtTiles;
            gridH = sqrtTiles;
        } else {
            gridW = tiles.length;
            gridH = 1;
        }

        // Get the two tangent axes for this face
        int[] coords = getFaceCoords(pos, face);
        int u = Math.floorMod(coords[0], gridW);
        int v = Math.floorMod(coords[1], gridH);

        return v * gridW + u;
    }

    /**
     * Get the 2D coordinates in the face plane from a 3D block position.
     */
    private static int[] getFaceCoords(BlockPos pos, Direction face) {
        return switch (face) {
            case UP, DOWN -> new int[]{pos.getX(), pos.getZ()};
            case NORTH    -> new int[]{-pos.getX(), -pos.getY()};
            case SOUTH    -> new int[]{pos.getX(), -pos.getY()};
            case WEST     -> new int[]{pos.getZ(), -pos.getY()};
            case EAST     -> new int[]{-pos.getZ(), -pos.getY()};
        };
    }
}
