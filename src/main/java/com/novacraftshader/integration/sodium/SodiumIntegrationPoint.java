package com.novacraftshader.integration.sodium;

/**
 * The places in Sodium where a Vulkan renderer would have to take over.
 *
 * <p>Named from the project plan section 9.3, which asks that each phase state
 * which of these this mod is responsible for rather than leaving the boundary
 * implicit. Naming them as a closed set is what makes that statement possible:
 * an integration either claims a point on this list or it does not touch
 * Sodium at all.
 *
 * <p>Nothing here is patched yet. The list exists so that support can be
 * declared and checked per Sodium version before any patching is written.
 */
public enum SodiumIntegrationPoint {

    /** Turning a chunk section's blocks into vertex data, off the main thread. */
    CHUNK_BUILD("chunk build"),

    /** Getting that vertex data into GPU memory. */
    BUFFER_UPLOAD("buffer upload"),

    /** Deciding which sections the camera can see. */
    VISIBILITY("visibility"),

    /** Issuing the draw calls for the sections that survived. */
    DRAW_SUBMISSION("draw submission");

    private final String label;

    SodiumIntegrationPoint(String label) {
        this.label = label;
    }

    /** A short human-readable name, for reports. */
    public String label() {
        return label;
    }
}
