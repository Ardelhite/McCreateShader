package com.novacraftshader.diagnostics;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.novacraftshader.DevMode;
import com.novacraftshader.integration.sodium.SodiumIntegration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One launch's worth of diagnostics on disk.
 *
 * <p>Lays out the tree the project plan section 11.4 asks for:
 *
 * <pre>
 * &lt;root&gt;/
 * ├── testcontroller.json          handshake, at a fixed path so a client finds it
 * ├── latest-run.txt               the current run id
 * └── runs/&lt;run-id&gt;/
 *     ├── manifest.json
 *     ├── capabilities.json
 *     ├── environment.json
 *     ├── logs/validation.jsonl
 *     └── scenes/&lt;scene-id&gt;/actual.png
 * </pre>
 *
 * <p>Runs are kept apart rather than overwritten so a failure can be compared
 * against the run before it, which is the whole basis of visual regression.
 */
public final class ArtifactRun {

    private static final Logger LOGGER = LoggerFactory.getLogger(ArtifactRun.class);
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().serializeNulls().create();

    private static final DateTimeFormatter RUN_ID_FORMAT =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);

    /** Overrides where artifacts go, for CI that collects from a build directory. */
    private static final String ROOT_PROPERTY = "novacraftshader.artifacts";

    /** Set by the build so a manifest can name the commit it came from. */
    private static final String GIT_COMMIT_PROPERTY = "novacraftshader.gitCommit";

    private final Path root;
    private final Path directory;
    private final String runId;
    private final Instant startedAt;
    private final List<Scene> scenes = new ArrayList<>();

    private ArtifactRun(Path root, Path directory, String runId, Instant startedAt) {
        this.root = root;
        this.directory = directory;
        this.runId = runId;
        this.startedAt = startedAt;
    }

    /**
     * A captured scene.
     *
     * @param id    the scene identifier the harness asked for
     * @param path  where the image landed
     * @param tick  client tick at capture
     * @param frame rendered frame at capture
     */
    public record Scene(String id, String path, long tick, long frame) {
    }

    /**
     * Begin a run.
     *
     * @param defaultRoot where artifacts go unless the property overrides it
     */
    public static ArtifactRun begin(Path defaultRoot) {
        String override = System.getProperty(ROOT_PROPERTY);
        Path root = (override == null || override.isBlank())
                ? defaultRoot
                : Path.of(override.trim());

        Instant startedAt = Instant.now();
        // The timestamp alone collides when two runs start in the same second,
        // which parallel CI jobs do.
        String runId = RUN_ID_FORMAT.format(startedAt) + "-" + ProcessHandle.current().pid();
        Path directory = root.resolve("runs").resolve(runId);

        ArtifactRun run = new ArtifactRun(root, directory, runId, startedAt);
        try {
            Files.createDirectories(run.logs());
            Files.writeString(root.resolve("latest-run.txt"), runId, StandardCharsets.UTF_8);
        } catch (IOException e) {
            LOGGER.warn("Could not prepare artifact directory {}: {}", directory, e.toString());
        }
        return run;
    }

    /** The root, where the handshake file lives. */
    public Path root() {
        return root;
    }

    /** This run's directory. */
    public Path directory() {
        return directory;
    }

    public String runId() {
        return runId;
    }

    public Path logs() {
        return directory.resolve("logs");
    }

    /** Where a scene's images go. Created on demand. */
    public Path sceneDirectory(String sceneId) {
        return directory.resolve("scenes").resolve(sceneId);
    }

    /** Record a captured scene for the manifest. */
    public synchronized void addScene(String id, Path path, long tick, long frame) {
        scenes.add(new Scene(id, path.toAbsolutePath().toString(), tick, frame));
    }

    public synchronized List<Scene> scenes() {
        return List.copyOf(scenes);
    }

    /**
     * Write {@code manifest.json} and {@code environment.json}.
     *
     * <p>Safe to call repeatedly: a harness usually writes one after each scene
     * so a killed run still leaves a readable manifest.
     *
     * @param report     the capability report, or null if the probe never ran
     * @param validation the validation collector, or null
     * @return the manifest file, or null if it could not be written
     */
    public synchronized Path writeManifest(CapabilityReport report,
                                           ValidationMessageCollector validation) {
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("schemaVersion", CapabilityReport.SCHEMA_VERSION);
        manifest.put("runId", runId);
        manifest.put("startedAt", startedAt.toString());
        manifest.put("writtenAt", Instant.now().toString());
        manifest.put("gitCommit", System.getProperty(GIT_COMMIT_PROPERTY, "unknown"));

        Map<String, Object> config = new LinkedHashMap<>();
        config.put("devBuild", DevMode.isDevBuild());
        config.put("validationRequested", DevMode.isValidationRequested());
        config.put("testControllerEnabled", DevMode.isTestControllerEnabled());
        manifest.put("config", config);

        if (report != null) {
            manifest.put("environment", report.environment());
            manifest.put("platform", Map.of(
                    "name", report.platform().name(),
                    "state", report.platform().state(),
                    "detail", report.platform().detail(),
                    "apiVersion", report.platform().apiVersion().toString(),
                    "resolvedLibrary",
                    String.valueOf(report.platform().libraries().resolvedLibrary())));
            manifest.put("instance", Map.of(
                    "state", report.instance().state(),
                    "enabledExtensions", report.instance().enabledExtensions(),
                    "enabledLayers", report.instance().enabledLayers(),
                    "instanceCreateFlags", report.instance().instanceCreateFlags()));
            manifest.put("selectedDevice", report.selection().selected() == null
                    ? null
                    : Map.of(
                            "name", report.selection().selected().name(),
                            "type", report.selection().selected().type(),
                            "driverVersion", report.selection().selected().driverVersion(),
                            "apiVersion", report.selection().selected().apiVersion().toString()));
            manifest.put("validationState", report.validation().state());
        }

        // Which terrain renderer drew the captures. Sodium replaces it, and the
        // pixels differ: across a full scene set the two disagree by a mean of
        // 0.24 to 0.54 per channel, and by up to 250 on a single foliage pixel.
        // A baseline is therefore only a baseline for the same Sodium state, and
        // a comparison that does not know which one it holds is comparing two
        // renderers and calling the difference a regression.
        SodiumIntegration.Survey sodium = SodiumIntegration.survey();
        Map<String, Object> sodiumSummary = new LinkedHashMap<>();
        sodiumSummary.put("installed", sodium.rawVersion() != null);
        sodiumSummary.put("version", sodium.rawVersion());
        sodiumSummary.put("state", sodium.state().name());
        sodiumSummary.put("adapter", sodium.adapterName());
        manifest.put("sodium", sodiumSummary);

        Map<String, Object> validationSummary = new LinkedHashMap<>();
        validationSummary.put("messageCount", validation == null ? 0 : validation.messages().size());
        validationSummary.put("failureCount", validation == null ? 0 : validation.failures().size());
        validationSummary.put("log", logs().resolve("validation.jsonl").toAbsolutePath().toString());
        manifest.put("validation", validationSummary);

        manifest.put("scenes", scenes());
        manifest.put("files", Map.of(
                "capabilities", directory.resolve("capabilities.json").toAbsolutePath().toString(),
                "environment", directory.resolve("environment.json").toAbsolutePath().toString(),
                // Minecraft's own log is written by log4j and is still open at
                // this point, so it is referenced rather than copied.
                "gameLog", root.getParent() == null
                        ? "unknown"
                        : root.getParent().resolve("logs").resolve("latest.log")
                                .toAbsolutePath().toString()));

        if (report != null) {
            write(directory.resolve("environment.json"), report.environment());
        }
        return write(directory.resolve("manifest.json"), manifest);
    }

    private static Path write(Path file, Object value) {
        try {
            Files.createDirectories(file.getParent());
            try (BufferedWriter writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
                GSON.toJson(value, writer);
            }
            return file;
        } catch (IOException e) {
            LOGGER.warn("Could not write {}: {}", file, e.toString());
            return null;
        }
    }
}
