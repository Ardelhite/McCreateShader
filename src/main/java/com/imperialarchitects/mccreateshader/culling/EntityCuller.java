package com.imperialarchitects.mccreateshader.culling;

import net.minecraft.world.entity.Entity;

/**
 * Distance-based entity culling. Supplements vanilla's frustum culling
 * with a configurable maximum render distance for entities.
 */
public final class EntityCuller {

    private EntityCuller() {}

    /**
     * Check if an entity should be rendered based on distance from camera.
     * Vanilla already handles frustum culling; this adds distance-based culling.
     *
     * @return true if the entity should be rendered
     */
    public static boolean shouldRender(Entity entity, double camX, double camY, double camZ) {
        CullingManager manager = CullingManager.getInstance();
        if (!manager.isEntityCullingEnabled()) {
            return true;
        }

        // Never cull the player entity or entities that explicitly disable culling
        if (entity.noCulling) {
            return true;
        }

        double dx = entity.getX() - camX;
        double dy = entity.getY() - camY;
        double dz = entity.getZ() - camZ;
        double distSq = dx * dx + dy * dy + dz * dz;

        if (distSq > manager.getEntityCullingDistanceSq()) {
            manager.incrementEntitiesCulled();
            return false;
        }

        manager.incrementEntitiesRendered();
        return true;
    }
}
