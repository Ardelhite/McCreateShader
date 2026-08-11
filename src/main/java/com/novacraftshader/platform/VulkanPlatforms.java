package com.novacraftshader.platform;

import org.lwjgl.system.Platform;

/**
 * Picks the {@link VulkanPlatform} for the machine the game is running on.
 *
 * <p>This is the one place an operating-system check is legitimate, and it
 * decides exactly one thing: which native library to look for. Everything after
 * this point -- which extensions to enable, which device to pick, which
 * features are usable -- comes from what the implementation reports about
 * itself.
 */
public final class VulkanPlatforms {

    private static VulkanPlatform current;

    private VulkanPlatforms() {}

    /** The platform for this machine. Cached; never null; never throws. */
    public static synchronized VulkanPlatform current() {
        if (current == null) {
            current = create();
        }
        return current;
    }

    private static VulkanPlatform create() {
        // LWJGL's own platform detection, so the answer matches the search
        // order VK.create() will actually use.
        return Platform.get() == Platform.MACOSX
                ? new MoltenVkPlatform()
                : new NativeVulkanPlatform();
    }
}
