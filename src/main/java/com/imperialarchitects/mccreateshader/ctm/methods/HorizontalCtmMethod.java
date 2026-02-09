package com.imperialarchitects.mccreateshader.ctm.methods;

import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Horizontal-only CTM method using 4 tiles.
 *
 * Only checks left/right neighbors along the face's horizontal axis.
 * Tiles:
 *   0 = isolated (no horizontal neighbors)
 *   1 = left end (neighbor on right only)
 *   2 = middle (neighbors on both sides)
 *   3 = right end (neighbor on left only)
 */
public final class HorizontalCtmMethod implements CtmMethod {

    @Override
    public String getId() { return "horizontal"; }

    @Override
    public int getExpectedTileCount() { return 4; }

    @Override
    public int getTileIndex(BlockGetter world, BlockPos pos, BlockState state,
                            Direction face, TextureAtlasSprite[] tiles) {
        if (tiles.length < 4) return 0;

        // For horizontal faces (UP/DOWN), use EAST/WEST.
        // For vertical faces, use the face-plane horizontal axis.
        Direction right = getHorizontalTangent(face);
        Direction left = right.getOpposite();

        boolean connectsLeft = connects(world, pos, pos.relative(left), state, face);
        boolean connectsRight = connects(world, pos, pos.relative(right), state, face);

        if (connectsLeft && connectsRight) return 2;   // middle
        if (connectsRight)                  return 1;   // left end
        if (connectsLeft)                   return 3;   // right end
        return 0;                                       // isolated
    }

    /**
     * Get the "right" direction when looking at a face from outside.
     */
    private static Direction getHorizontalTangent(Direction face) {
        return switch (face) {
            case UP, DOWN -> Direction.EAST;
            case NORTH    -> Direction.WEST;
            case SOUTH    -> Direction.EAST;
            case WEST     -> Direction.SOUTH;
            case EAST     -> Direction.NORTH;
        };
    }
}
