package com.imperialarchitects.mccreateshader.culling;

import net.minecraft.client.Camera;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.Vec3;

/**
 * Distance-based block entity culling. Supplements the chunk-level
 * frustum culling with per-block-entity distance checks.
 */
public final class BlockEntityCuller {

    /** Maximum render distance for block entities, squared. */
    private static final double MAX_DISTANCE_SQ = 96.0 * 96.0; // 96 blocks

    private BlockEntityCuller() {}

    /**
     * Check if a block entity should be rendered based on distance from camera.
     *
     * @param blockEntity the block entity to check
     * @param camera      the active camera (from BlockEntityRenderDispatcher)
     * @return true if the block entity should be rendered
     */
    public static boolean shouldRender(BlockEntity blockEntity, Camera camera) {
        CullingManager manager = CullingManager.getInstance();
        if (!manager.isBlockEntityCullingEnabled()) {
            return true;
        }

        if (camera == null) {
            return true;
        }

        BlockPos pos = blockEntity.getBlockPos();
        Vec3 camPos = camera.getPosition();
        double dx = pos.getX() + 0.5 - camPos.x;
        double dy = pos.getY() + 0.5 - camPos.y;
        double dz = pos.getZ() + 0.5 - camPos.z;
        double distSq = dx * dx + dy * dy + dz * dz;

        if (distSq > MAX_DISTANCE_SQ) {
            manager.incrementBlockEntitiesCulled();
            return false;
        }

        return true;
    }
}
