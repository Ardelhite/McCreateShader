package com.novacraft.core.config;

/**
 * Platform-independent configuration value.
 * Implementations are provided by the platform bridge (e.g., ForgeConfigBridge).
 */
public interface ConfigValue<T> {
    T get();
    void set(T value);
    T getDefault();
}
