package com.imperialarchitects.mccreateshader.culling;

import net.minecraft.client.Camera;
import net.minecraft.world.phys.Vec3;

/**
 * Distance-based particle culling. Skips rendering particles that are
 * too far from the camera to be meaningfully visible.
 */
public final class ParticleCuller {

    private static final double DEFAULT_MAX_DISTANCE_SQ = 128.0 * 128.0; // 128 blocks

    private ParticleCuller() {}

    /**
     * Check if a particle at the given position should be rendered.
     *
     * @param particleX particle world X position
     * @param particleY particle world Y position
     * @param particleZ particle world Z position
     * @param camera    the active camera
     * @return true if the particle should be rendered
     */
    public static boolean shouldRender(double particleX, double particleY, double particleZ, Camera camera) {
        CullingManager manager = CullingManager.getInstance();
        if (!manager.isParticleCullingEnabled()) {
            return true;
        }

        Vec3 camPos = camera.getPosition();
        double dx = particleX - camPos.x;
        double dy = particleY - camPos.y;
        double dz = particleZ - camPos.z;
        double distSq = dx * dx + dy * dy + dz * dz;

        if (distSq > DEFAULT_MAX_DISTANCE_SQ) {
            manager.incrementParticlesCulled();
            return false;
        }

        return true;
    }
}
