package com.imperialarchitects.mccreateshader.culling;

import org.joml.FrustumIntersection;
import org.joml.Matrix4f;

/**
 * Enhanced frustum culling using JOML's FrustumIntersection for efficient AABB tests.
 * Provides fast intersection testing against the view frustum.
 *
 * Integration with the chunk rendering pipeline happens in Phase 5.
 */
public final class FrustumCuller {

    private final FrustumIntersection frustumIntersection = new FrustumIntersection();
    private boolean initialized = false;

    /**
     * Update the frustum planes from the combined model-view-projection matrix.
     */
    public void update(Matrix4f modelViewProjection) {
        frustumIntersection.set(modelViewProjection);
        initialized = true;
    }

    /**
     * Test if an AABB is at least partially inside the frustum.
     *
     * @return true if the AABB intersects or is inside the frustum
     */
    public boolean isBoxVisible(float minX, float minY, float minZ, float maxX, float maxY, float maxZ) {
        if (!initialized) return true;
        return frustumIntersection.testAab(minX, minY, minZ, maxX, maxY, maxZ);
    }

    /**
     * Test if a sphere is at least partially inside the frustum.
     *
     * @return true if the sphere intersects or is inside the frustum
     */
    public boolean isSphereVisible(float x, float y, float z, float radius) {
        if (!initialized) return true;
        return frustumIntersection.testSphere(x, y, z, radius);
    }

    /**
     * Test if a point is inside the frustum.
     */
    public boolean isPointVisible(float x, float y, float z) {
        if (!initialized) return true;
        return frustumIntersection.testPoint(x, y, z);
    }

    public boolean isInitialized() {
        return initialized;
    }
}
