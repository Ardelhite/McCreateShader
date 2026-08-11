package com.novacraftshader.headless;

import com.novacraftshader.api.NovaCraftShaderCompute;
import com.novacraftshader.compute.ComputeSelfTest;
import com.novacraftshader.core.VulkanProbe;
import com.novacraftshader.diagnostics.CapabilityReport;
import com.novacraftshader.diagnostics.CapabilityReporter;
import com.novacraftshader.diagnostics.ValidationMessage;
import com.novacraftshader.diagnostics.ValidationMessageCollector;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Runs the Vulkan layer without Minecraft.
 *
 * <p>Exists because the thing this project most needs to test is the thing the
 * development machine cannot provide. Validation Layers are hosted by the
 * Vulkan loader, and on macOS MoltenVK is loaded directly as an ICD with no
 * loader in front of it, so validation is simply unavailable there. A silent
 * mistake like a descriptor write with a zero count gets through unnoticed.
 *
 * <p>Everything below the mod's integration layer -- platform, capability,
 * core, compute, diagnostics -- depends on nothing from Minecraft. So it runs
 * here: a plain JVM, no game, no window, no GPU required. Point it at a machine
 * with a Vulkan loader and the validation layer installed, including a software
 * implementation such as Mesa lavapipe, and it exercises the real code paths
 * with the real layer watching.
 *
 * <pre>
 * java -cp "lib/*" com.novacraftshader.headless.HeadlessMain [output-directory]
 * </pre>
 *
 * <p>Exit status is 0 when the probe found a device, the compute self-test
 * matched the CPU reference, and validation reported nothing.
 */
public final class HeadlessMain {

    private static final Logger LOGGER = LoggerFactory.getLogger(HeadlessMain.class);
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().serializeNulls().create();

    private HeadlessMain() {}

    public static void main(String[] args) {
        // The gates these properties open are the whole point of running here,
        // so default them on. A caller can still turn validation off explicitly.
        System.setProperty("novacraftshader.dev", "true");
        if (System.getProperty("novacraftshader.vulkan.validation") == null) {
            System.setProperty("novacraftshader.vulkan.validation", "true");
        }
        // The TestController is a Minecraft-side feature and has no business
        // opening a socket in a headless run.
        System.setProperty("novacraftshader.testcontroller", "off");

        Path output = Path.of(args.length > 0 ? args[0] : "novacraftshader-headless");
        try {
            Files.createDirectories(output);
        } catch (IOException e) {
            LOGGER.error("Cannot create {}: {}", output, e.toString());
            return;
        }

        int status = run(output);
        LOGGER.info("Headless run finished with status {}", status);
        System.exit(status);
    }

    private static int run(Path output) {
        VulkanProbe.ProbeResult probe = VulkanProbe.run(
                output.resolve("validation.jsonl"),
                version(),
                "n/a (headless)",
                "n/a (headless)");

        CapabilityReport report = probe.report();
        CapabilityReporter.logSummary(report);
        CapabilityReporter.write(report, output);

        if (probe.context() == null || probe.context().selectedDevice() == null) {
            LOGGER.error("No Vulkan device: {}",
                    probe.context() == null ? "no context" : probe.context().detail());
            return 2;
        }

        // Kept beside the other artifacts, so a CI run can carry it forward.
        probe.context().setPipelineCachePath(output.resolve("pipeline-cache.bin"));

        ContractCheck.Result contracts = ContractCheck.run(probe.context());
        write(output.resolve("contract-check.json"), contracts);
        LOGGER.info("Binding contract check: {}", contracts.detail());

        NovaCraftShaderCompute.install(probe.context());
        PublicApiCheck.Result api = PublicApiCheck.run();
        write(output.resolve("public-api-check.json"), api);
        LOGGER.info("Public API check: {}", api.detail());

        GraphicsCheck.Result graphics = GraphicsCheck.run(probe.context(), output);
        write(output.resolve("graphics-check.json"), graphics);
        LOGGER.info("Graphics check: {}", graphics.detail());

        SwapchainCheck.Result swapchain = SwapchainCheck.run(probe.context());
        write(output.resolve("swapchain-check.json"), swapchain);
        LOGGER.info("Swapchain check: {}", swapchain.detail());

        StressCheck.Result stress = StressCheck.run();
        write(output.resolve("stress-check.json"), stress);
        LOGGER.info("Stress check: {}", stress.detail());

        ComputeSelfTest.Result compute = ComputeSelfTest.run(probe.context());
        write(output.resolve("compute-selftest.json"), compute);
        LOGGER.info("Compute self-test: {}", compute.detail());

        NovaCraftShaderCompute.uninstall();

        // Close before counting. Destroying the device and instance is itself
        // work the layer checks, and it is exactly where use-after-free and
        // leaked-object complaints surface.
        probe.context().close();

        ValidationMessageCollector validation = probe.validation();
        List<ValidationMessage> failures =
                validation == null ? List.of() : validation.failures();
        if (validation != null) {
            write(output.resolve("validation-summary.json"), summary(validation));
            validation.close();
        }

        if (validation != null) {
            for (ValidationMessage note : validation.messages()) {
                if (note.isEnvironmental()) {
                    LOGGER.warn("Environment [{}]: {}", note.messageId(), note.message());
                }
            }
        }
        for (ValidationMessage failure : failures) {
            LOGGER.error("Validation {} [{}]: {}",
                    failure.severity(), failure.messageId(), failure.message());
        }

        if (!api.passed()) {
            LOGGER.error("The public API is not usable: {}", api.detail());
            return 7;
        }
        if (!graphics.passed()) {
            for (String failure : graphics.failures()) {
                LOGGER.error("Graphics failure: {}", failure);
            }
            return 9;
        }
        if (!swapchain.passed()) {
            for (String failure : swapchain.failures()) {
                LOGGER.error("Swapchain failure: {}", failure);
            }
            return 10;
        }
        if (!stress.passed()) {
            for (String failure : stress.failures()) {
                LOGGER.error("Stress failure: {}", failure);
            }
            return 8;
        }
        if (!contracts.passed()) {
            LOGGER.error("The binding contract check is not working: {}", contracts.detail());
            return 6;
        }
        if (!compute.passed()) {
            return 3;
        }
        if (compute.leakedAllocations() > 0) {
            LOGGER.error("{} device memory allocation(s) leaked",
                    compute.leakedAllocations());
            return 4;
        }
        if (!failures.isEmpty()) {
            LOGGER.error("{} validation error(s) or warning(s); see validation.jsonl",
                    failures.size());
            return 5;
        }

        LOGGER.info("All checks passed.");
        return 0;
    }

    /**
     * A summary that is meaningful whether or not the layer was present.
     *
     * <p>Zero failures because validation was watching and saw nothing is a
     * very different result from zero failures because nothing was watching,
     * and a CI log has to be able to tell them apart.
     */
    private static Summary summary(ValidationMessageCollector validation) {
        List<ValidationMessage> messages = validation.messages();
        return new Summary(
                messages.size(),
                validation.failures().size(),
                (int) messages.stream().filter(ValidationMessage::isEnvironmental).count(),
                messages.stream().map(ValidationMessage::messageId).distinct().toList());
    }

    /**
     * @param messageCount     every message the layer produced
     * @param failureCount     those that fail the run
     * @param environmentCount complaints about the machine rather than the code
     * @param messageIds       distinct message IDs, for allowlist maintenance
     */
    private record Summary(int messageCount, int failureCount, int environmentCount,
                           List<String> messageIds) {
    }

    private static void write(Path file, Object value) {
        try {
            Files.writeString(file, GSON.toJson(value) + "\n", StandardCharsets.UTF_8);
        } catch (IOException e) {
            LOGGER.warn("Cannot write {}: {}", file, e.toString());
        }
    }

    private static String version() {
        String implementation = HeadlessMain.class.getPackage().getImplementationVersion();
        return implementation != null ? implementation : "dev";
    }
}
