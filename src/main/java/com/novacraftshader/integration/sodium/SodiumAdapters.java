package com.novacraftshader.integration.sodium;

import java.util.List;

/**
 * The compatibility matrix asked for by project plan section 9.3.
 *
 * <p>One entry per line of Sodium this mod knows. A version outside every entry
 * gets no adapter, which is the intended answer rather than a gap: patching
 * internals whose shape has not been checked is how a rendering mod corrupts a
 * world's display in ways that look like a Sodium bug.
 */
public final class SodiumAdapters {

    private static final List<SodiumAdapter> KNOWN = List.of(
            new Sodium08Adapter(),
            new Sodium06Adapter());

    private SodiumAdapters() {}

    /** Every adapter, newest line first. */
    public static List<SodiumAdapter> known() {
        return KNOWN;
    }

    /**
     * The adapter for a version.
     *
     * @return the adapter, or null when no entry claims this version
     */
    public static SodiumAdapter select(SodiumVersion version) {
        if (version == null) {
            return null;
        }
        for (SodiumAdapter adapter : KNOWN) {
            if (adapter.supports(version)) {
                return adapter;
            }
        }
        return null;
    }

    /** The version ranges covered, for a report that has to say what is missing. */
    public static String describeCoverage() {
        return String.join(", ", KNOWN.stream().map(SodiumAdapter::name).toList());
    }
}
