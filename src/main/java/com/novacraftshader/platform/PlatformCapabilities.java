package com.novacraftshader.platform;

import com.novacraftshader.capability.ApiVersion;
import com.novacraftshader.capability.FeatureState;

import java.util.Set;

/**
 * What the platform layer found before any {@code VkInstance} exists: whether a
 * Vulkan implementation loaded, which instance-level extensions and layers it
 * offers, and why it is in the state it is in.
 *
 * <p>Everything above this layer decides what to enable from these values
 * rather than from the operating system name.
 *
 * @param state       whether Vulkan is usable, and how well
 * @param detail      why it is in this state, in terms a user can act on
 * @param apiVersion  highest instance API version the implementation supports
 * @param extensions  instance extensions the implementation reports
 * @param layers      instance layers the implementation reports
 * @param libraries   which library loaded, and what was tried to get there
 */
public record PlatformCapabilities(
        FeatureState state,
        String detail,
        ApiVersion apiVersion,
        Set<String> extensions,
        Set<String> layers,
        NativeLibraryPlan libraries
) {

    public PlatformCapabilities {
        extensions = Set.copyOf(extensions);
        layers = Set.copyOf(layers);
    }

    /** Build a capabilities record for a platform that could not load at all. */
    public static PlatformCapabilities unavailable(String detail, NativeLibraryPlan libraries) {
        return new PlatformCapabilities(
                FeatureState.UNAVAILABLE, detail, ApiVersion.NONE, Set.of(), Set.of(), libraries);
    }

    public boolean hasExtension(String name) {
        return extensions.contains(name);
    }

    public boolean hasLayer(String name) {
        return layers.contains(name);
    }

    /** Whether a Vulkan implementation loaded and can be queried. */
    public boolean isUsable() {
        return state.isUsable();
    }
}
