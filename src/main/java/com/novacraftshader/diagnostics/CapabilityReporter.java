package com.novacraftshader.diagnostics;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Writes {@link CapabilityReport} to disk and summarizes it in the game log.
 *
 * <p>The file is the artifact CI keeps; the log summary is what a user can be
 * asked to paste. Both come from the same record so they cannot disagree.
 */
public final class CapabilityReporter {

    private static final Logger LOGGER = LoggerFactory.getLogger(CapabilityReporter.class);
    private static final Gson GSON = new GsonBuilder()
            .setPrettyPrinting()
            .serializeNulls()
            .create();

    private CapabilityReporter() {}

    /**
     * Write the report as JSON.
     *
     * @param report    the report to write
     * @param directory where {@code capabilities.json} goes
     * @return the file written, or null if it could not be written
     */
    public static Path write(CapabilityReport report, Path directory) {
        Path file = directory.resolve("capabilities.json");
        try {
            Files.createDirectories(directory);
            try (BufferedWriter writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
                GSON.toJson(report, writer);
            }
            LOGGER.info("Capability report written to {}", file.toAbsolutePath());
            return file;
        } catch (IOException e) {
            LOGGER.warn("Could not write capability report to {}: {}", file, e.toString());
            return null;
        }
    }

    /**
     * Log a short human-readable summary.
     *
     * <p>Deliberately not just "Vulkan initialization failed": the project plan
     * section 14 asks for the missing piece and the fallback that was taken.
     */
    public static void logSummary(CapabilityReport report) {
        CapabilityReport.PlatformSection platform = report.platform();

        LOGGER.info("Vulkan platform '{}' is {}: {}",
                platform.name(), platform.state(), platform.detail());

        if (!platform.state().isUsable()) {
            for (var attempt : platform.libraries().attempts()) {
                LOGGER.info("  tried {} -> {}", attempt.library(), attempt.detail());
            }
            LOGGER.info("  Minecraft continues on OpenGL; no rendering behaviour changes.");
            return;
        }

        LOGGER.info("  instance API {}, {} instance extensions, {} layers available",
                platform.apiVersion(), platform.extensions().size(), platform.layers().size());
        LOGGER.info("  validation is {}: {}",
                report.validation().state(), report.validation().detail());

        CapabilityReport.InstanceSection instance = report.instance();
        LOGGER.info("  instance {}: {}", instance.state(), instance.detail());
        if (!instance.state().isUsable()) {
            return;
        }

        List<com.novacraftshader.core.PhysicalDeviceInfo> devices = report.devices();
        LOGGER.info("  {} physical device(s) enumerated", devices.size());
        for (var device : devices) {
            LOGGER.info("    [{}] {} ({}, API {}, {} MiB device-local, compute={}, graphics={})",
                    device.index(), device.name(), device.type(), device.apiVersion(),
                    device.deviceLocalMemoryBytes() / (1024 * 1024),
                    device.hasComputeQueue(), device.hasGraphicsQueue());
        }

        LOGGER.info("  {}", report.selection().reason());
        for (var candidate : report.selection().candidates()) {
            if (!candidate.eligible()) {
                LOGGER.info("    [{}] {} rejected: {}",
                        candidate.index(), candidate.name(), candidate.reason());
            }
        }
    }
}
