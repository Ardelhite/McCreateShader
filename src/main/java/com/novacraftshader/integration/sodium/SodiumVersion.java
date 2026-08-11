package com.novacraftshader.integration.sodium;

/**
 * A Sodium version, parsed far enough to compare.
 *
 * <p>Sodium reports itself as {@code 0.8.12+mc1.21.1}: a three-part version, a
 * build metadata suffix naming the Minecraft version, and sometimes a
 * pre-release part such as {@code 0.8.13-beta.2+mc1.21.1}. Only the numeric
 * parts are ordered here. A pre-release is kept so it can be reported, but it
 * does not change where the version sorts -- a beta of 0.8.13 exposes the same
 * internals as the release far more often than not, and treating it as an
 * entirely separate version would leave every beta unsupported for no reason.
 *
 * @param major       first component
 * @param minor       second component
 * @param patch       third component, or 0 when absent
 * @param preRelease  the {@code -beta.2} part without its dash, or null
 * @param raw         the string as Sodium reported it
 */
public record SodiumVersion(int major, int minor, int patch, String preRelease, String raw) {

    /**
     * Parse a version string.
     *
     * @return the version, or null when it does not look like one; the caller
     *         should treat that as an unknown version rather than guessing
     */
    public static SodiumVersion parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }

        // Drop build metadata: "+mc1.21.1" names Minecraft, not Sodium, and its
        // digits would otherwise be read as version components.
        String core = raw;
        int plus = core.indexOf('+');
        if (plus >= 0) {
            core = core.substring(0, plus);
        }

        String preRelease = null;
        int dash = core.indexOf('-');
        if (dash >= 0) {
            preRelease = core.substring(dash + 1);
            core = core.substring(0, dash);
        }

        String[] parts = core.split("\\.");
        if (parts.length < 2) {
            return null;
        }
        try {
            int major = Integer.parseInt(parts[0]);
            int minor = Integer.parseInt(parts[1]);
            int patch = parts.length > 2 ? Integer.parseInt(parts[2]) : 0;
            return new SodiumVersion(major, minor, patch, preRelease, raw);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Whether this version is at least {@code major.minor}. */
    public boolean atLeast(int otherMajor, int otherMinor) {
        return major > otherMajor || (major == otherMajor && minor >= otherMinor);
    }

    /** Whether this version is at most {@code major.minor}, patches included. */
    public boolean atMost(int otherMajor, int otherMinor) {
        return major < otherMajor || (major == otherMajor && minor <= otherMinor);
    }

    /** Whether this is a beta, alpha or release candidate. */
    public boolean isPreRelease() {
        return preRelease != null;
    }

    @Override
    public String toString() {
        return raw;
    }
}
