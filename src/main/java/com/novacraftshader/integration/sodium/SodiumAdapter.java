package com.novacraftshader.integration.sodium;

import java.util.List;

/**
 * What this mod knows about one line of Sodium versions.
 *
 * <p>Project plan section 9.3 asks that patches to Sodium internals be confined
 * to a version adapter and that a compatibility matrix be kept per version. An
 * adapter is one row of that matrix: the versions it claims, the integration
 * points it covers, and the internal members it depends on.
 *
 * <p>Adapters carry no compile-time reference to Sodium. One build has to face
 * several Sodium versions and a machine with none, and a compiled reference
 * would make both impossible.
 */
public interface SodiumAdapter {

    /** A name for reports, e.g. {@code "0.6.x - 0.8.x"}. */
    String name();

    /** Whether this adapter claims the given Sodium version. */
    boolean supports(SodiumVersion version);

    /** The internal members this adapter depends on, across all its points. */
    List<SodiumAnchor> anchors();

    /** The integration points this adapter can take over once patching exists. */
    default List<SodiumIntegrationPoint> points() {
        return anchors().stream().map(SodiumAnchor::point).distinct().toList();
    }
}
