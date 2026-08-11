package com.novacraftshader.capability;

/**
 * Lifecycle state of a capability layer, per the project plan section 6.
 *
 * <p>Every feature the mod exposes reports one of these instead of a bare
 * boolean, so callers can tell "this GPU cannot do it" apart from "it works but
 * through a slower path" apart from "we tried and it broke".
 */
public enum FeatureState {

    /** The implementation or the device cannot provide this at all. */
    UNAVAILABLE,

    /** Usable, but not turned on by default. */
    AVAILABLE,

    /** Currently on and running through its intended path. */
    ENABLED,

    /** On, but running through a fallback with reduced capability. */
    DEGRADED,

    /** Initialization or a runtime check failed. */
    FAILED;

    /** Whether the feature can be used at all right now. */
    public boolean isUsable() {
        return this == ENABLED || this == DEGRADED;
    }
}
