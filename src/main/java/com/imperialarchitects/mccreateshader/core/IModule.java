package com.imperialarchitects.mccreateshader.core;

/**
 * Interface for feature modules that can be independently enabled/disabled.
 */
public interface IModule {

    /**
     * @return unique identifier for this module (e.g. "memory", "culling")
     */
    String getId();

    /**
     * @return human-readable display name
     */
    String getDisplayName();

    /**
     * @return true if this module is currently enabled via config
     */
    boolean isEnabled();

    /**
     * Called when the module should initialize its resources.
     * Only called if {@link #isEnabled()} returns true.
     */
    void onEnable();

    /**
     * Called when the module should release its resources.
     */
    void onDisable();

    /**
     * @return true if this module requires client-side only (rendering, shaders, etc.)
     */
    default boolean isClientOnly() {
        return false;
    }
}
