package com.novacraftshader.capability;

/**
 * A decoded Vulkan version number.
 *
 * <p>Vulkan packs versions into a single int. Reports keep the decoded form so
 * they stay readable without a decoder ring.
 */
public record ApiVersion(int major, int minor, int patch) {

    public static final ApiVersion NONE = new ApiVersion(0, 0, 0);

    /** Decode a {@code VK_MAKE_API_VERSION}-packed integer. */
    public static ApiVersion decode(int packed) {
        return new ApiVersion((packed >>> 22) & 0x7F, (packed >>> 12) & 0x3FF, packed & 0xFFF);
    }

    /** Whether this version is at least {@code major.minor}. */
    public boolean isAtLeast(int major, int minor) {
        return this.major > major || (this.major == major && this.minor >= minor);
    }

    @Override
    public String toString() {
        return major + "." + minor + "." + patch;
    }
}
