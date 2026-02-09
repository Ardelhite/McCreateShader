package com.imperialarchitects.mccreateshader.ctm.methods;

import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Full CTM method with 47 tiles (OptiFine "ctm" method).
 *
 * Examines 8 neighbors in the face plane to determine connectivity.
 * Each face has up to 4 edge neighbors and 4 corner neighbors,
 * producing a connectivity bitmask that maps to one of 47 tile variants.
 *
 * Bitmask layout (viewing the face from outside the block):
 *   bit 0 = top-left corner
 *   bit 1 = top edge
 *   bit 2 = top-right corner
 *   bit 3 = left edge
 *   bit 4 = right edge
 *   bit 5 = bottom-left corner
 *   bit 6 = bottom edge
 *   bit 7 = bottom-right corner
 *
 * Corner connectivity only counts if both adjacent edges connect.
 */
public final class FullCtmMethod implements CtmMethod {

    /**
     * Lookup table: 256 bitmask combinations → 47 tile indices.
     * Corners are masked by adjacent edges in getTileIndex(), so
     * many entries map to the same tile.
     */
    private static final int[] TILE_MAP = buildTileMap();

    @Override
    public String getId() { return "ctm"; }

    @Override
    public int getExpectedTileCount() { return 47; }

    @Override
    public int getTileIndex(BlockGetter world, BlockPos pos, BlockState state,
                            Direction face, TextureAtlasSprite[] tiles) {
        if (tiles.length < 47) return 0;

        // Get the two tangent axes for this face
        Direction[] tangents = getFaceTangents(face);
        Direction up = tangents[0];
        Direction right = tangents[1];

        // Check 8 neighbors in the face plane
        boolean topLeft     = connects(world, pos, pos.relative(up).relative(right.getOpposite()), state, face);
        boolean top         = connects(world, pos, pos.relative(up), state, face);
        boolean topRight    = connects(world, pos, pos.relative(up).relative(right), state, face);
        boolean left        = connects(world, pos, pos.relative(right.getOpposite()), state, face);
        boolean rightSide   = connects(world, pos, pos.relative(right), state, face);
        boolean bottomLeft  = connects(world, pos, pos.relative(up.getOpposite()).relative(right.getOpposite()), state, face);
        boolean bottom      = connects(world, pos, pos.relative(up.getOpposite()), state, face);
        boolean bottomRight = connects(world, pos, pos.relative(up.getOpposite()).relative(right), state, face);

        // Build bitmask (corners only count if both adjacent edges connect)
        int mask = 0;
        if (topLeft && top && left)         mask |= 1;       // bit 0
        if (top)                            mask |= (1 << 1); // bit 1
        if (topRight && top && rightSide)   mask |= (1 << 2); // bit 2
        if (left)                           mask |= (1 << 3); // bit 3
        if (rightSide)                      mask |= (1 << 4); // bit 4
        if (bottomLeft && bottom && left)   mask |= (1 << 5); // bit 5
        if (bottom)                         mask |= (1 << 6); // bit 6
        if (bottomRight && bottom && rightSide) mask |= (1 << 7); // bit 7

        return TILE_MAP[mask];
    }

    /**
     * Get the tangent directions for a face (up and right when viewed from outside).
     */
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

    /**
     * Build the 256-entry bitmask → tile index lookup table.
     * Uses the standard OptiFine CTM 47-tile mapping.
     */
    private static int[] buildTileMap() {
        int[] map = new int[256];

        // The 47 canonical tile patterns (OptiFine standard):
        // Each tile index corresponds to a specific edge+corner pattern.
        // We enumerate all 256 bitmask values and map to the correct tile.

        for (int mask = 0; mask < 256; mask++) {
            boolean tl = (mask & 1) != 0;       // top-left corner
            boolean t  = (mask & 2) != 0;        // top edge
            boolean tr = (mask & 4) != 0;        // top-right corner
            boolean l  = (mask & 8) != 0;        // left edge
            boolean r  = (mask & 16) != 0;       // right edge
            boolean bl = (mask & 32) != 0;       // bottom-left corner
            boolean b  = (mask & 64) != 0;       // bottom edge
            boolean br = (mask & 128) != 0;      // bottom-right corner

            // Encode edges as 4-bit: t=8, r=4, b=2, l=1
            int edges = (t ? 8 : 0) | (r ? 4 : 0) | (b ? 2 : 0) | (l ? 1 : 0);

            // Count corners (already masked by edges in getTileIndex)
            int corners = (tl ? 1 : 0) + (tr ? 1 : 0) + (bl ? 1 : 0) + (br ? 1 : 0);

            map[mask] = mapToTile(edges, tl, tr, bl, br, corners);
        }

        return map;
    }

    /**
     * Map edge connectivity + corners to OptiFine tile index (0-46).
     */
    private static int mapToTile(int edges, boolean tl, boolean tr,
                                  boolean bl, boolean br, int corners) {
        // No edges connected → isolated block
        if (edges == 0) return 0;

        // All 4 edges connected
        if (edges == 15) {
            if (corners == 4) return 46;  // fully connected
            if (corners == 3) {
                if (!tl) return 5;
                if (!tr) return 6;
                if (!bl) return 9;
                return 10;  // !br
            }
            if (corners == 2) {
                if (!tl && !tr) return 1;
                if (!bl && !br) return 3;
                if (!tl && !bl) return 4;
                if (!tr && !br) return 8;
                if (!tl && !br) return 14;
                return 15;  // !tr && !bl
            }
            if (corners == 1) {
                if (br) return 2;
                if (bl) return 7;
                if (tr) return 11;
                return 13;  // tl
            }
            return 12;  // corners == 0
        }

        // 3 edges connected
        if (edges == 14) { // t+r+b (no left)
            if (tr && br) return 43;
            if (tr) return 39;
            if (br) return 35;
            return 31;
        }
        if (edges == 13) { // t+b+l (no right)
            if (tl && bl) return 44;
            if (tl) return 40;
            if (bl) return 36;
            return 32;
        }
        if (edges == 11) { // t+r+l (no bottom)
            if (tl && tr) return 42;
            if (tl) return 38;
            if (tr) return 34;
            return 30;
        }
        if (edges == 7) { // r+b+l (no top)
            if (bl && br) return 41;
            if (bl) return 37;
            if (br) return 33;
            return 29;
        }

        // 2 edges connected
        if (edges == 12) return 16; // t+r
        if (edges == 10) return 17; // t+b (vertical stripe)
        if (edges == 9)  return 18; // t+l
        if (edges == 6)  return 19; // r+b
        if (edges == 5)  return 20; // r+l (horizontal stripe)
        if (edges == 3)  return 21; // b+l

        // 1 edge connected
        if (edges == 8) return 22; // top only
        if (edges == 4) return 23; // right only
        if (edges == 2) return 24; // bottom only
        if (edges == 1) return 25; // left only

        // 2 opposite edges
        // (already handled above in 2-edge cases)

        return 0;
    }
}
