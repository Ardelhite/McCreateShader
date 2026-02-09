package com.imperialarchitects.mccreateshader.compat;

import com.imperialarchitects.mccreateshader.mixin.MixinPlugin;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.util.*;

/**
 * Central manager for mod compatibility.
 * Detects known mods and provides compatibility information.
 *
 * Detected mods:
 * - Create / Flywheel — rendering pipeline conflicts
 * - Sodium / Embeddium — chunk rendering conflicts
 * - Iris / Oculus — shader pipeline conflicts
 * - CTM / Continuity — connected texture conflicts
 * - OptiFine — general rendering conflicts
 */
public final class ModCompatManager {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final ModCompatManager INSTANCE = new ModCompatManager();

    private final Map<String, CompatInfo> detectedMods = new LinkedHashMap<>();
    private boolean scanned = false;

    private ModCompatManager() {}

    public static ModCompatManager getInstance() {
        return INSTANCE;
    }

    /**
     * Scan for known compatible/incompatible mods.
     * Called during mod initialization.
     */
    public void scan() {
        if (scanned) return;

        // Check mods using MixinPlugin's early detection
        if (MixinPlugin.isFlywheelPresent()) {
            detectedMods.put("flywheel", new CompatInfo(
                    "Flywheel/Create", CompatLevel.PARTIAL,
                    "Rendering mixins disabled to avoid conflicts. " +
                    "Create mod visuals use Flywheel pipeline."
            ));
        }

        if (MixinPlugin.isSodiumPresent()) {
            detectedMods.put("sodium", new CompatInfo(
                    "Sodium/Embeddium", CompatLevel.PARTIAL,
                    "Chunk rendering mixins disabled. " +
                    "Using Sodium's rendering pipeline instead."
            ));
        }

        if (MixinPlugin.isIrisPresent()) {
            detectedMods.put("iris", new CompatInfo(
                    "Iris/Oculus", CompatLevel.PARTIAL,
                    "Shader pipeline mixins disabled. " +
                    "Using Iris shader pipeline instead."
            ));
        }

        if (MixinPlugin.isCtmModPresent()) {
            detectedMods.put("ctm", new CompatInfo(
                    "CTM/Continuity", CompatLevel.PARTIAL,
                    "CTM mixins disabled. " +
                    "Using external CTM mod instead."
            ));
        }

        // Check for OptiFine (known to conflict heavily)
        if (isClassPresent("net.optifine.Config")) {
            detectedMods.put("optifine", new CompatInfo(
                    "OptiFine", CompatLevel.INCOMPATIBLE,
                    "OptiFine is not compatible with McCreateShader. " +
                    "Many features overlap and conflict."
            ));
        }

        scanned = true;

        // Log detected mods
        if (!detectedMods.isEmpty()) {
            LOGGER.info("Mod compatibility scan: {} mods detected", detectedMods.size());
            for (var entry : detectedMods.entrySet()) {
                CompatInfo info = entry.getValue();
                LOGGER.info("  {} [{}]: {}", info.displayName, info.level, info.description);
            }
        } else {
            LOGGER.info("Mod compatibility scan: no conflicting mods detected");
        }
    }

    /**
     * Check if a specific mod is detected.
     */
    public boolean isModDetected(String modId) {
        return detectedMods.containsKey(modId);
    }

    /**
     * Get compatibility info for a detected mod.
     */
    public CompatInfo getCompatInfo(String modId) {
        return detectedMods.get(modId);
    }

    /**
     * Get all detected mod compatibility entries.
     */
    public Collection<CompatInfo> getAllDetectedMods() {
        return Collections.unmodifiableCollection(detectedMods.values());
    }

    /**
     * Check if any incompatible mods are present.
     */
    public boolean hasIncompatibleMods() {
        return detectedMods.values().stream()
                .anyMatch(info -> info.level == CompatLevel.INCOMPATIBLE);
    }

    /**
     * Get a summary of compatibility status.
     */
    public String getStatusSummary() {
        if (detectedMods.isEmpty()) return "No conflicts detected";

        long incompatible = detectedMods.values().stream()
                .filter(i -> i.level == CompatLevel.INCOMPATIBLE).count();
        long partial = detectedMods.values().stream()
                .filter(i -> i.level == CompatLevel.PARTIAL).count();

        if (incompatible > 0) {
            return incompatible + " incompatible mod(s) detected!";
        }
        if (partial > 0) {
            return partial + " mod(s) with partial compatibility";
        }
        return "All mods compatible";
    }

    private static boolean isClassPresent(String className) {
        try {
            Class.forName(className, false, ModCompatManager.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    /**
     * Compatibility level with a detected mod.
     */
    public enum CompatLevel {
        /** Fully compatible, no conflicts. */
        COMPATIBLE,
        /** Partially compatible, some features disabled. */
        PARTIAL,
        /** Incompatible, may cause crashes or visual issues. */
        INCOMPATIBLE
    }

    /**
     * Compatibility information for a detected mod.
     */
    public record CompatInfo(String displayName, CompatLevel level, String description) {}
}
