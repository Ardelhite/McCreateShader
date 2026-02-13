package com.novacraft.client.render.culling;

import com.novacraft.forge.ForgeConfigBridge;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

/**
 * Central manager for all culling subsystems.
 * Updated once per frame from LevelRenderer to capture camera state.
 */
public final class CullingManager {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final CullingManager INSTANCE = new CullingManager();

    private double camX, camY, camZ;
    private long frameCount;

    // Per-frame statistics
    private int entitiesCulled;
    private int entitiesRendered;
    private int blockEntitiesCulled;
    private int particlesCulled;
    private int leafFacesCulled;

    private CullingManager() {}

    public static CullingManager getInstance() {
        return INSTANCE;
    }

    /**
     * Called at the start of each frame's renderLevel to capture camera state.
     */
    public void updateFrame(double camX, double camY, double camZ) {
        this.camX = camX;
        this.camY = camY;
        this.camZ = camZ;
        this.frameCount++;

        // Log stats every 600 frames (~10 seconds at 60fps)
        if (frameCount % 600 == 0 && frameCount > 0) {
            logStats();
        }

        // Reset per-frame counters
        entitiesCulled = 0;
        entitiesRendered = 0;
        blockEntitiesCulled = 0;
        particlesCulled = 0;
        leafFacesCulled = 0;
    }

    private void logStats() {
        if (entitiesCulled > 0 || blockEntitiesCulled > 0 || particlesCulled > 0) {
            LOGGER.debug("Culling stats: entities={}/{}, blockEntities culled={}, particles culled={}, leaf faces culled={}",
                    entitiesRendered, entitiesRendered + entitiesCulled,
                    blockEntitiesCulled, particlesCulled, leafFacesCulled);
        }
    }

    public double getCamX() { return camX; }
    public double getCamY() { return camY; }
    public double getCamZ() { return camZ; }

    public void incrementEntitiesCulled() { entitiesCulled++; }
    public void incrementEntitiesRendered() { entitiesRendered++; }
    public void incrementBlockEntitiesCulled() { blockEntitiesCulled++; }
    public void incrementParticlesCulled() { particlesCulled++; }
    public void incrementLeafFacesCulled() { leafFacesCulled++; }

    public boolean isEntityCullingEnabled() {
        return ForgeConfigBridge.CULLING.enableEntityCulling.get();
    }

    public boolean isBlockEntityCullingEnabled() {
        return ForgeConfigBridge.CULLING.enableBlockEntityCulling.get();
    }

    public boolean isParticleCullingEnabled() {
        return ForgeConfigBridge.CULLING.enableParticleCulling.get();
    }

    public boolean isLeafCullingEnabled() {
        return ForgeConfigBridge.CULLING.enableLeafCulling.get();
    }

    public double getEntityCullingDistanceSq() {
        double d = ForgeConfigBridge.CULLING.entityCullingDistance.get();
        return d * d;
    }
}
