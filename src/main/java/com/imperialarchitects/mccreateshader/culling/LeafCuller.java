package com.imperialarchitects.mccreateshader.culling;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Culls internal faces between adjacent leaf blocks.
 * In forests, this significantly reduces the triangle count by
 * skipping faces that are between two leaf blocks and thus invisible.
 */
public final class LeafCuller {

    private LeafCuller() {}

    /**
     * Check if the face between two blocks should be culled due to leaf adjacency.
     *
     * @param state       the block state being rendered
     * @param level       the block getter
     * @param pos         position of the block being rendered
     * @param face        the face direction
     * @param neighborPos position of the neighbor block
     * @return true if the face should be culled (not rendered)
     */
    public static boolean shouldCullFace(BlockState state, BlockGetter level, BlockPos pos, Direction face, BlockPos neighborPos) {
        CullingManager manager = CullingManager.getInstance();
        if (!manager.isLeafCullingEnabled()) {
            return false;
        }

        // Only apply to leaf blocks
        if (!(state.getBlock() instanceof LeavesBlock)) {
            return false;
        }

        // Cull if neighbor is also a leaf block (any type)
        BlockState neighborState = level.getBlockState(neighborPos);
        if (neighborState.getBlock() instanceof LeavesBlock) {
            manager.incrementLeafFacesCulled();
            return true;
        }

        return false;
    }
}
