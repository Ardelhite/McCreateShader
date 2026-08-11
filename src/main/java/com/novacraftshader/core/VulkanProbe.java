package com.novacraftshader.core;

import com.novacraftshader.DevMode;
import com.novacraftshader.capability.ApiVersion;
import com.novacraftshader.capability.FeatureState;
import com.novacraftshader.diagnostics.CapabilityReport;
import com.novacraftshader.diagnostics.ValidationMessageCollector;
import com.novacraftshader.platform.PlatformCapabilities;
import com.novacraftshader.platform.VulkanPlatform;
import com.novacraftshader.platform.VulkanPlatforms;
import org.lwjgl.Version;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

/**
 * Brings Vulkan up and describes what it found.
 *
 * <p>Answers the Phase 0 question -- on this machine, right now, what can
 * Vulkan do -- and leaves the context open so compute can use it.
 *
 * <p>Never throws. A machine with no Vulkan produces a report saying so and a
 * context that politely refuses everything.
 */
public final class VulkanProbe {

    private static final Logger LOGGER = LoggerFactory.getLogger(VulkanProbe.class);

    private VulkanProbe() {}

    /**
     * What a probe produced.
     *
     * @param context    the live Vulkan context; the caller owns closing it
     * @param report     the capability report
     * @param validation the collector, or null when validation was not running
     */
    public record ProbeResult(VulkanContext context,
                              CapabilityReport report,
                              ValidationMessageCollector validation) {
    }

    /**
     * Run a full probe.
     *
     * @param validationLog    where validation messages are appended as JSON
     *                         Lines, or null to keep them in memory only
     * @param modVersion       version string for the report
     * @param minecraftVersion version string for the report
     * @param neoForgeVersion  version string for the report
     */
    public static ProbeResult run(Path validationLog,
                                  String modVersion,
                                  String minecraftVersion,
                                  String neoForgeVersion) {
        VulkanPlatform platform = VulkanPlatforms.current();
        PlatformCapabilities caps = platform.detectCapabilities();

        // Only touch the collector once Vulkan is known to be loadable.
        // Verifying that class pulls in LWJGL's debug-utils callback types, and
        // on a machine with no Vulkan at all those are not there to be loaded.
        ValidationMessageCollector collector = null;
        if (caps.isUsable() && DevMode.isValidationRequested()) {
            collector = new ValidationMessageCollector(validationLog);
        }

        CapabilityReport.Environment environment =
                environment(modVersion, minecraftVersion, neoForgeVersion);

        VulkanContext context = null;
        try {
            context = VulkanContext.create(platform, collector);
            return new ProbeResult(context, report(context, collector, environment), collector);
        } catch (Throwable t) {
            // A probe must never be the reason Minecraft fails to start.
            LOGGER.error("Vulkan probe failed unexpectedly", t);
            return new ProbeResult(context,
                    failedReport(platform, caps, collector, environment, t), collector);
        }
    }

    /** Build a report describing a context. */
    public static CapabilityReport report(VulkanContext context,
                                          ValidationMessageCollector collector,
                                          CapabilityReport.Environment environment) {
        PlatformCapabilities caps = context.platformCapabilities();
        VulkanPlatform platform = context.platform();

        CapabilityReport.PlatformSection platformSection = new CapabilityReport.PlatformSection(
                platform.name(), caps.state(), caps.detail(), caps.apiVersion(),
                caps.extensions(), caps.layers(), platform.nativeLibraries());

        VulkanInstanceManager instance = context.instance();
        CapabilityReport.InstanceSection instanceSection = new CapabilityReport.InstanceSection(
                instance.state(),
                instance.detail(),
                instance.apiVersion(),
                instance.enabledExtensions(),
                instance.enabledLayers(),
                "0x" + Integer.toHexString(platform.instanceCreateFlags()));

        return new CapabilityReport(
                CapabilityReport.SCHEMA_VERSION,
                Instant.now().toString(),
                environment,
                platformSection,
                instanceSection,
                context.devices(),
                context.selection(),
                validationSection(collector, caps, platform));
    }

    private static CapabilityReport.ValidationSection validationSection(
            ValidationMessageCollector collector, PlatformCapabilities caps,
            VulkanPlatform platform) {

        if (!DevMode.isValidationRequested()) {
            return new CapabilityReport.ValidationSection(
                    FeatureState.AVAILABLE,
                    "Not requested. Set -Dnovacraftshader.vulkan.validation=true in a dev run.",
                    0);
        }
        if (!caps.isUsable()) {
            return new CapabilityReport.ValidationSection(
                    FeatureState.UNAVAILABLE,
                    "Requested, but there is no Vulkan implementation to validate.",
                    0);
        }
        if (collector == null) {
            return new CapabilityReport.ValidationSection(
                    FeatureState.FAILED, "Requested but no collector was created.", 0);
        }
        if (!caps.hasLayer(VulkanPlatform.VALIDATION_LAYER)) {
            return new CapabilityReport.ValidationSection(
                    FeatureState.UNAVAILABLE,
                    "The " + VulkanPlatform.VALIDATION_LAYER + " layer is not installed. "
                            + platform.validationLayerHint(),
                    collector.messages().size());
        }
        return new CapabilityReport.ValidationSection(
                FeatureState.ENABLED,
                "Validation layer active; messages are written to validation.jsonl.",
                collector.messages().size());
    }

    private static CapabilityReport failedReport(VulkanPlatform platform,
                                                 PlatformCapabilities caps,
                                                 ValidationMessageCollector collector,
                                                 CapabilityReport.Environment environment,
                                                 Throwable cause) {
        return new CapabilityReport(
                CapabilityReport.SCHEMA_VERSION,
                Instant.now().toString(),
                environment,
                new CapabilityReport.PlatformSection(
                        platform.name(), FeatureState.FAILED, "Probe threw: " + cause,
                        caps.apiVersion(), caps.extensions(), caps.layers(),
                        platform.nativeLibraries()),
                new CapabilityReport.InstanceSection(
                        FeatureState.FAILED, "Probe threw before completing: " + cause,
                        ApiVersion.NONE, List.of(), List.of(), "0x0"),
                List.of(),
                new PhysicalDeviceSelector(PhysicalDeviceSelector.Requirements.compute())
                        .select(List.of()),
                validationSection(collector, caps, platform));
    }

    private static CapabilityReport.Environment environment(String modVersion,
                                                            String minecraftVersion,
                                                            String neoForgeVersion) {
        return new CapabilityReport.Environment(
                System.getProperty("os.name", "unknown"),
                System.getProperty("os.version", "unknown"),
                System.getProperty("os.arch", "unknown"),
                System.getProperty("java.version", "unknown"),
                Version.getVersion(),
                modVersion,
                minecraftVersion,
                neoForgeVersion);
    }
}
