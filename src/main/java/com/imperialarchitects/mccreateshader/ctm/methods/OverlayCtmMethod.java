package com.imperialarchitects.mccreateshader.ctm.methods;

import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Overlay CTM method using 17 tiles.
 *
 * Renders an overlay texture on top of the base block texture where
 * neighboring blocks differ. Used for border/transition effects
 * (e.g., grass borders on paths, stone borders on dirt).
 *
 * Tiles (overlay edges and corners):
 *   0  = no overlay (fully surrounded by same block)
 *   1  = top edge overlay
 *   2  = right edge overlay
 *   3  = bottom edge overlay
 *   4  = left edge overlay
 *   5  = top-left corner overlay
 *   6  = top-right corner overlay
 *   7  = bottom-right corner overlay
 *   8  = bottom-left corner overlay
 *   9  = top + right edges
 *   10 = right + bottom edges
 *   11 = bottom + left edges
 *   12 = top + left edges
 *   13 = top + bottom edges (horizontal stripe gap)
 *   14 = left + right edges (vertical stripe gap)
 *   15 = all four edges
 *   16 = no match (border on all sides including corners)
 */
public final class OverlayCtmMethod implements CtmMethod {

    @Override
    public String getId() { return "overlay"; }

    @Override
    public int getExpectedTileCount() { return 17; }

    @Override
    public int getTileIndex(BlockGetter world, BlockPos pos, BlockState state,
                            Direction face, TextureAtlasSprite[] tiles) {
        if (tiles.length < 17) return 0;

        Direction[] tangents = getFaceTangents(face);
        Direction up = tangents[0];
        Direction right = tangents[1];

        // For overlay, we check where the block does NOT connect
        // (the overlay appears where there's a different block)
        boolean t = !connects(world, pos, pos.relative(up), state, face);
        boolean r = !connects(world, pos, pos.relative(right), state, face);
        boolean b = !connects(world, pos, pos.relative(up.getOpposite()), state, face);
        boolean l = !connects(world, pos, pos.relative(right.getOpposite()), state, face);

        if (!t && !r && !b && !l) {
            // Check corners for inner corner overlays
            boolean tlCorner = !connects(world, pos, pos.relative(up).relative(right.getOpposite()), state, face);
            boolean trCorner = !connects(world, pos, pos.relative(up).relative(right), state, face);
            boolean brCorner = !connects(world, pos, pos.relative(up.getOpposite()).relative(right), state, face);
            boolean blCorner = !connects(world, pos, pos.relative(up.getOpposite()).relative(right.getOpposite()), state, face);

            if (tlCorner) return 5;
            if (trCorner) return 6;
            if (brCorner) return 7;
            if (blCorner) return 8;
            return 0; // fully connected, no overlay needed
        }

        // Edge combinations
        if (t && r && b && l) return 15; // all four edges
        if (t && b && !r && !l) return 13; // horizontal stripe gap
        if (l && r && !t && !b) return 14; // vertical stripe gap
        if (t && r) return 9;
        if (r && b) return 10;
        if (b && l) return 11;
        if (t && l) return 12;
        if (t) return 1;
        if (r) return 2;
        if (b) return 3;
        if (l) return 4;

        return 16; // fallback: complex border
    }

    private static Direction[] getFaceTangents(Direction face) {
        return switch (face) {
            case UP    -> new Direction[]{Direction.SOUTH, Direction.EAST};
            case DOWN  -> new Direction[]{Direction.NORTH, Direction.EAST};
            case NORTH -> new Direction[]{Direction.UP, Direction.WEST};
            case SOUTH -> new Direction[]{Direction.UP, Direction.EAST};
            case WEST  -> new Direction[]{Direction.UP, Direction.SOUTH};
            case EAST  -> new Direction[]{Direction.UP, Direction.NORTH};
        };
    }
}
