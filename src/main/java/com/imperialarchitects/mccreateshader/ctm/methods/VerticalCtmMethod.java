package com.imperialarchitects.mccreateshader.ctm.methods;

import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Vertical-only CTM method using 4 tiles.
 *
 * Only checks top/bottom neighbors along the face's vertical axis.
 * Tiles:
 *   0 = isolated (no vertical neighbors)
 *   1 = top end (neighbor below only)
 *   2 = middle (neighbors above and below)
 *   3 = bottom end (neighbor above only)
 */
public final class VerticalCtmMethod implements CtmMethod {

    @Override
    public String getId() { return "vertical"; }

    @Override
    public int getExpectedTileCount() { return 4; }

    @Override
    public int getTileIndex(BlockGetter world, BlockPos pos, BlockState state,
                            Direction face, TextureAtlasSprite[] tiles) {
        if (tiles.length < 4) return 0;

        // For UP/DOWN faces, "vertical" means SOUTH/NORTH.
        // For side faces, "vertical" is always UP/DOWN.
        Direction up = getVerticalTangent(face);
        Direction down = up.getOpposite();

        boolean connectsUp = connects(world, pos, pos.relative(up), state, face);
        boolean connectsDown = connects(world, pos, pos.relative(down), state, face);

        if (connectsUp && connectsDown) return 2;   // middle
        if (connectsDown)               return 1;   // top end
        if (connectsUp)                 return 3;   // bottom end
        return 0;                                    // isolated
    }

    private static Direction getVerticalTangent(Direction face) {
        return switch (face) {
            case UP    -> Direction.SOUTH;
            case DOWN  -> Direction.NORTH;
            default    -> Direction.UP;
        };
    }
}
