package com.novacraftshader.integration.sodium;

import com.mojang.logging.LogUtils;
import com.novacraftshader.capability.FeatureState;
import net.neoforged.fml.ModList;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * What this mod can do with the Sodium that is actually installed.
 *
 * <p>Project plan section 9.1 asks that the presence of this mod not force a
 * renderer patch, and 9.3 that any patching of Sodium internals be confined to
 * a version adapter with a compatibility matrix behind it. This class is the
 * whole of the Sodium contact surface at this phase: it looks, it reports, and
 * it changes nothing. Sodium keeps drawing the world exactly as it would if
 * this mod were not installed.
 *
 * <p>Reporting first is what the later phases need. When a Vulkan chunk renderer
 * does exist, the question "may it run here" has to be answerable before it
 * runs, and answerable from a launch log afterwards. {@link #survey} produces
 * that answer; whether it is acted on is a separate decision made later.
 */
public final class SodiumIntegration {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** Sodium's mod id, unchanged across every version this matrix covers. */
    private static final String MOD_ID = "sodium";

    private SodiumIntegration() {}

    /**
     * The outcome of looking at the installed Sodium.
     *
     * @param state       what this adds up to, in the vocabulary the capability
     *                    report already uses
     * @param version     the version found, or null when Sodium is absent or
     *                    reports something unparseable
     * @param rawVersion  the version string exactly as reported, or null
     * @param adapterName the matrix entry claiming this version, or null
     * @param covered     integration points whose anchors all hold
     * @param broken      anchors that did not hold, each with what was missing
     * @param summary     one line fit for a log or a report
     */
    public record Survey(FeatureState state,
                         SodiumVersion version,
                         String rawVersion,
                         String adapterName,
                         List<SodiumIntegrationPoint> covered,
                         List<String> broken,
                         String summary) {

        /** Whether a Vulkan terrain path would be allowed to attach here. */
        public boolean isIntegrationAllowed() {
            return state == FeatureState.AVAILABLE;
        }
    }

    /**
     * Look at the installed Sodium and decide what is supportable.
     *
     * <p>The result is {@link FeatureState#AVAILABLE} at best, never
     * {@code ENABLED}: an adapter that passes its anchor check has been shown to
     * fit, not switched on. Nothing in this phase switches it on.
     */
    public static Survey survey() {
        Optional<String> installed = installedVersion();
        if (installed.isEmpty()) {
            return absent();
        }

        String raw = installed.get();
        SodiumVersion version = SodiumVersion.parse(raw);
        if (version == null) {
            return unreadable(raw);
        }

        SodiumAdapter adapter = SodiumAdapters.select(version);
        if (adapter == null) {
            return unsupported(version, raw);
        }

        return checkAnchors(adapter, version, raw);
    }

    /** Log the survey at startup, so a bug report carries it without being asked. */
    public static void logSummary(Survey survey) {
        if (survey.state() == FeatureState.UNAVAILABLE && survey.rawVersion() == null) {
            LOGGER.info("Sodium integration: {}", survey.summary());
            return;
        }
        LOGGER.info("Sodium integration: {}", survey.summary());
        for (String failure : survey.broken()) {
            LOGGER.warn("  Sodium anchor failed: {}", failure);
        }
    }

    // ---- outcomes ----

    private static Survey checkAnchors(SodiumAdapter adapter,
                                       SodiumVersion version,
                                       String raw) {
        // Sodium's own loader, not ours: in a modded launch both are children of
        // the same transforming loader, but asking the class we are checking
        // against is the only form of this that stays right if that changes.
        ClassLoader loader = SodiumIntegration.class.getClassLoader();

        List<SodiumIntegrationPoint> covered = new ArrayList<>();
        List<String> broken = new ArrayList<>();
        List<SodiumIntegrationPoint> failedPoints = new ArrayList<>();

        for (SodiumAnchor anchor : adapter.anchors()) {
            String failure = anchor.check(loader);
            if (failure == null) {
                if (!failedPoints.contains(anchor.point()) && !covered.contains(anchor.point())) {
                    covered.add(anchor.point());
                }
            } else {
                broken.add(anchor.point().label() + ": " + failure);
                failedPoints.add(anchor.point());
                covered.remove(anchor.point());
            }
        }

        if (broken.isEmpty()) {
            return new Survey(FeatureState.AVAILABLE, version, raw, adapter.name(),
                    covered, List.of(),
                    "Sodium " + raw + " matches " + adapter.name()
                            + "; all " + adapter.anchors().size() + " anchors hold. Nothing is "
                            + "patched -- Sodium is drawing the world as it always does.");
        }

        // Some anchors held, so the version is recognisable but has moved. That
        // is worth distinguishing from an unknown version: it says the matrix
        // needs a new row rather than that this Sodium is a stranger.
        return new Survey(FeatureState.DEGRADED, version, raw, adapter.name(),
                covered, broken,
                "Sodium " + raw + " was matched to " + adapter.name() + ", but "
                        + broken.size() + " of " + adapter.anchors().size()
                        + " anchors have moved. Integration is refused for this version; "
                        + "the matrix needs an entry for it.");
    }

    private static Survey absent() {
        return new Survey(FeatureState.UNAVAILABLE, null, null, null,
                List.of(), List.of(),
                "Sodium is not installed; nothing to integrate with.");
    }

    private static Survey unreadable(String raw) {
        return new Survey(FeatureState.FAILED, null, raw, null,
                List.of(), List.of(),
                "Sodium reports version '" + raw + "', which does not parse. "
                        + "Treating it as unsupported.");
    }

    private static Survey unsupported(SodiumVersion version, String raw) {
        return new Survey(FeatureState.UNAVAILABLE, version, raw, null,
                List.of(), List.of(),
                "Sodium " + raw + " is outside the compatibility matrix ("
                        + SodiumAdapters.describeCoverage() + "). Sodium keeps working; "
                        + "no Vulkan terrain path would attach here.");
    }

    private static Optional<String> installedVersion() {
        try {
            return ModList.get()
                    .getModContainerById(MOD_ID)
                    .map(mod -> mod.getModInfo().getVersion().toString());
        } catch (Throwable t) {
            // ModList is not available before mod loading finishes. A survey run
            // that early should read as "not found", not bring down startup.
            LOGGER.debug("Could not read the mod list: {}", t.toString());
            return Optional.empty();
        }
    }
}
