package com.novacraftshader.testing;

import com.mojang.blaze3d.platform.NativeImage;
import com.novacraftshader.compute.ComputeSelfTest;
import com.novacraftshader.core.VulkanContext;
import com.novacraftshader.integration.InteropCapabilities;
import com.novacraftshader.integration.MetalLayerBridge;
import com.novacraftshader.integration.VulkanBridge;
import com.novacraftshader.integration.sodium.SodiumAdapters;
import com.novacraftshader.integration.sodium.SodiumAnchor;
import com.novacraftshader.integration.sodium.SodiumIntegration;
import com.novacraftshader.integration.sodium.SodiumIntegrationPoint;
import com.novacraftshader.graphics.RenderPath;
import com.novacraftshader.diagnostics.ArtifactRun;
import com.novacraftshader.diagnostics.CapabilityReport;
import com.novacraftshader.diagnostics.ValidationMessage;
import com.novacraftshader.diagnostics.ValidationMessageCollector;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.server.IntegratedServer;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/**
 * The commands the TestController understands.
 *
 * <p>Each one runs on the socket's own thread and hops onto the client thread
 * only for the part that has to. Waiting commands never occupy the client
 * thread, or {@code wait-frames} would deadlock against the frames it waits for.
 *
 * <p>Commands belonging to phases that have not landed answer
 * {@link TestProtocol.Status#UNSUPPORTED} rather than quietly succeeding. A test
 * harness must be able to tell "renderer switched" from "nothing to switch yet".
 */
final class TestCommands {

    /** How long a command may take when the request does not say. */
    private static final long DEFAULT_TIMEOUT_MS = 30_000;

    private final Supplier<CapabilityReport> reportSupplier;
    private final Supplier<ValidationMessageCollector> validationSupplier;
    private final Supplier<VulkanContext> vulkanSupplier;
    private final Supplier<VulkanBridge> bridgeSupplier;
    private final Supplier<MetalLayerBridge> metalBridgeSupplier;
    private final ArtifactRun run;

    TestCommands(Supplier<CapabilityReport> reportSupplier,
                 Supplier<ValidationMessageCollector> validationSupplier,
                 Supplier<VulkanContext> vulkanSupplier,
                 Supplier<VulkanBridge> bridgeSupplier,
                 Supplier<MetalLayerBridge> metalBridgeSupplier,
                 ArtifactRun run) {
        this.reportSupplier = reportSupplier;
        this.validationSupplier = validationSupplier;
        this.vulkanSupplier = vulkanSupplier;
        this.bridgeSupplier = bridgeSupplier;
        this.metalBridgeSupplier = metalBridgeSupplier;
        this.run = run;
    }

    /** Names the controller accepts, for the {@code help} response. */
    static List<String> names() {
        return List.of("help", "wait-ready", "create-world", "load-world", "disconnect",
                "command", "teleport", "camera", "time", "weather", "freeze", "unfreeze",
                "respawn",
                "set-options", "set-resolution", "hide-gui", "stay-focused",
                "set-renderer", "set-shaderpack", "metal-overlay", "window-mode", "metal-probe",
                "wait-frames", "wait-chunks", "wait-stable", "capture", "benchmark",
                "compute-selftest",
                "dump-capabilities", "dump-interop", "dump-sodium", "dump-renderpath",
                "suppress-pass", "dump-validation", "write-manifest",
                "shutdown");
    }

    TestProtocol.Response dispatch(TestProtocol.Request request) {
        long timeout = request.timeoutMs() > 0 ? request.timeoutMs() : DEFAULT_TIMEOUT_MS;

        return switch (request.command()) {
            case "help" -> TestProtocol.Response.ok(request, "Available commands.", names());
            case "wait-ready" -> waitReady(request, timeout);
            case "create-world" -> createWorld(request, timeout);
            case "load-world" -> loadWorld(request, timeout);
            case "disconnect" -> disconnect(request, timeout);
            case "command" -> rawCommand(request, timeout);
            case "teleport" -> teleport(request, timeout);
            case "camera" -> camera(request, timeout);
            case "time" -> serverCommand(request, timeout,
                    "time set " + (long) request.number("ticks", 6000));
            case "weather" -> weather(request, timeout);
            case "freeze" -> serverCommand(request, timeout, "tick freeze");
            case "unfreeze" -> serverCommand(request, timeout, "tick unfreeze");
            case "set-options" -> setOptions(request, timeout);
            case "set-resolution" -> setResolution(request, timeout);
            case "hide-gui" -> onClient(request, timeout,
                    () -> ClientScene.hideGui(request.number("hide", 1) != 0));
            case "stay-focused" -> onClient(request, timeout, ClientScene::stayFocused);
            case "respawn" -> onClient(request, timeout, ClientScene::respawn);
            case "wait-frames" -> waitFrames(request, timeout);
            case "wait-chunks" -> waitChunks(request, timeout);
            case "wait-stable" -> waitStable(request, timeout);
            case "capture" -> capture(request, timeout);
            case "benchmark" -> benchmark(request);
            case "compute-selftest" -> computeSelfTest(request);
            case "dump-interop" -> dumpInterop(request, timeout);
            case "dump-sodium" -> dumpSodium(request);
            case "dump-renderpath" -> dumpRenderPath(request);
            case "suppress-pass" -> suppressPass(request, timeout);
            case "dump-capabilities" -> dumpCapabilities(request);
            case "dump-validation" -> dumpValidation(request);
            case "write-manifest" -> writeManifest(request);
            case "shutdown" -> shutdown(request);

            case "set-renderer" -> setRenderer(request, timeout);
            case "metal-overlay" -> metalOverlay(request, timeout);
            case "window-mode" -> windowMode(request);
            case "metal-probe" -> TestProtocol.Response.ok(request,
                    "Native Metal bridge probe.",
                    com.novacraftshader.metal.MetalBridge.probe());
            case "set-shaderpack" -> TestProtocol.Response.unsupported(request,
                    "Shader pack selection arrives with Iris compatibility in phase 5.");

            default -> TestProtocol.Response.error(request,
                    "Unknown command '" + request.command() + "'. Known commands: " + names());
        };
    }

    // ---- commands ----

    private TestProtocol.Response waitReady(TestProtocol.Request request, long timeout) {
        // Ready means the resource reload overlay is gone and a screen is up.
        // Before that, rendering is not representative of anything.
        return poll(request, timeout, "the client to finish loading", () -> {
            Minecraft mc = Minecraft.getInstance();
            return mc.getOverlay() == null && (mc.screen != null || mc.level != null);
        });
    }

    private TestProtocol.Response createWorld(TestProtocol.Request request, long timeout) {
        String world = request.string("world", null);
        if (world == null) {
            return TestProtocol.Response.error(request, "Missing required argument 'world'.");
        }
        long seed = (long) request.number("seed", 0);
        boolean flat = !"normal".equalsIgnoreCase(request.string("preset", "flat"));

        TestProtocol.Response started = onClient(request, timeout,
                () -> ClientScene.createWorld(world, seed, flat));
        if (started.status() != TestProtocol.Status.OK) {
            return started;
        }

        // Creating a world also enters it. Generating terrain takes a while, so
        // this gets its own generous wait rather than the caller's budget.
        return poll(request, Math.max(timeout, 120_000), "world '" + world + "' to be ready",
                () -> Minecraft.getInstance().level != null
                        && Minecraft.getInstance().player != null);
    }

    private TestProtocol.Response disconnect(TestProtocol.Request request, long timeout) {
        TestProtocol.Response left = onClient(request, timeout, ClientScene::disconnect);
        if (left.status() != TestProtocol.Status.OK) {
            return left;
        }
        return poll(request, timeout, "the world to unload",
                () -> Minecraft.getInstance().level == null);
    }

    private TestProtocol.Response rawCommand(TestProtocol.Request request, long timeout) {
        String command = request.string("cmd", null);
        if (command == null || command.isBlank()) {
            return TestProtocol.Response.error(request, "command needs a 'cmd' argument.");
        }
        // Leading slash is accepted for readability in scripts.
        return serverCommand(request, timeout,
                command.startsWith("/") ? command.substring(1) : command);
    }

    private TestProtocol.Response setOptions(TestProtocol.Request request, long timeout) {
        Map<String, Object> args = request.args();
        if (args == null || args.isEmpty()) {
            return TestProtocol.Response.error(request,
                    "set-options needs at least one option. Known options: "
                            + ClientScene.optionNames());
        }
        return onClient(request, timeout, () -> ClientScene.setOptions(args));
    }

    private TestProtocol.Response setResolution(TestProtocol.Request request, long timeout) {
        int width = (int) request.number("width", -1);
        int height = (int) request.number("height", -1);
        if (width <= 0 || height <= 0) {
            return TestProtocol.Response.error(request,
                    "set-resolution needs numeric width and height.");
        }
        return onClient(request, timeout, () -> ClientScene.setResolution(width, height));
    }

    private TestProtocol.Response loadWorld(TestProtocol.Request request, long timeout) {
        String world = request.string("world", null);
        if (world == null) {
            return TestProtocol.Response.error(request, "Missing required argument 'world'.");
        }

        TestProtocol.Response started = onClient(request, timeout, () -> {
            Minecraft mc = Minecraft.getInstance();
            if (mc.level != null) {
                return "A world is already loaded; disconnect first.";
            }
            mc.createWorldOpenFlows().openWorld(world, () -> {});
            return null;
        });
        if (started.status() != TestProtocol.Status.OK) {
            return started;
        }

        // Same generous floor as create-world. A caller-supplied budget that
        // expires mid-load does not stop the load: the open flow keeps the
        // session lock, and a retried load-world then collides with it
        // (OverlappingFileLockException) and can wedge the open flow on its
        // "Reading world data" screen until the process exits.
        return poll(request, Math.max(timeout, 120_000), "world '" + world + "' to finish loading",
                () -> Minecraft.getInstance().level != null
                        && Minecraft.getInstance().player != null);
    }

    private TestProtocol.Response teleport(TestProtocol.Request request, long timeout) {
        double x = request.number("x", Double.NaN);
        double y = request.number("y", Double.NaN);
        double z = request.number("z", Double.NaN);
        if (Double.isNaN(x) || Double.isNaN(y) || Double.isNaN(z)) {
            return TestProtocol.Response.error(request, "teleport needs numeric x, y and z.");
        }
        return serverCommand(request, timeout, "tp @p " + x + " " + y + " " + z);
    }

    private TestProtocol.Response camera(TestProtocol.Request request, long timeout) {
        float yaw = (float) request.number("yaw", Double.NaN);
        float pitch = (float) request.number("pitch", Double.NaN);
        if (Float.isNaN(yaw) || Float.isNaN(pitch)) {
            return TestProtocol.Response.error(request, "camera needs numeric yaw and pitch.");
        }

        return onClient(request, timeout, () -> {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null) {
                return "No player; load a world first.";
            }
            // Set both the current and previous rotation, or the first frame
            // after the change interpolates from the old angle.
            mc.player.setYRot(yaw);
            mc.player.yRotO = yaw;
            mc.player.setXRot(pitch);
            mc.player.xRotO = pitch;
            return null;
        });
    }

    private TestProtocol.Response weather(TestProtocol.Request request, long timeout) {
        String weather = request.string("weather", "clear");
        if (!List.of("clear", "rain", "thunder").contains(weather)) {
            return TestProtocol.Response.error(request,
                    "weather must be clear, rain or thunder; got '" + weather + "'.");
        }
        return serverCommand(request, timeout, "weather " + weather);
    }

    private TestProtocol.Response waitFrames(TestProtocol.Request request, long timeout) {
        long count = (long) request.number("count", 5);
        long target = FrameCounter.frame() + count;
        return poll(request, timeout, count + " frames to render",
                () -> FrameCounter.frame() >= target);
    }

    /**
     * Wait until terrain has finished building.
     *
     * <p>A frame count is not enough on its own: the renderer happily draws
     * frames with sections still queued, so a screenshot taken too early shows
     * holes where chunks have not been meshed yet. That looks exactly like a
     * rendering regression.
     *
     * <p>Requires the queue to stay empty across several polls, because a
     * single empty moment happens between batches.
     */
    private TestProtocol.Response waitChunks(TestProtocol.Request request, long timeout) {
        int required = (int) request.number("stableChecks", 5);
        int[] consecutive = {0};

        return poll(request, timeout, "terrain to finish building", () -> {
            Minecraft mc = Minecraft.getInstance();
            if (mc.level == null) {
                return false;
            }
            var dispatcher = mc.levelRenderer.getSectionRenderDispatcher();
            boolean settled = mc.levelRenderer.hasRenderedAllSections()
                    && dispatcher.isQueueEmpty()
                    && dispatcher.getToBatchCount() == 0;

            consecutive[0] = settled ? consecutive[0] + 1 : 0;
            return consecutive[0] >= required;
        });
    }

    /**
     * Wait until the picture stops changing.
     *
     * <p>A fixed frame count is not enough. Minecraft carries renderer state
     * that converges slowly rather than settling at once -- the HUD vignette,
     * for instance, moves one percent of the way to its target per frame, so it
     * is still visibly wrong hundreds of frames in. Two runs that each waited
     * twenty frames disagreed across four fifths of the screen because of it.
     *
     * <p>On timeout this reports the residual delta rather than just failing.
     * A scene that never settles is animated, and the number says by how much,
     * which is what a per-scene tolerance should be based on.
     */
    private TestProtocol.Response waitStable(TestProtocol.Request request, long timeout) {
        // Zero by default: consecutive frames must be exactly equal. Allowing
        // even a single unit of drift hides slow convergence, which looks
        // settled frame to frame while still being far from where it ends up.
        // The HUD vignette moves well under one unit per frame and was still
        // 26 units away from its limit after sixty seconds of "stable" frames.
        int tolerance = (int) request.number("tolerance", 0);
        int required = (int) request.number("stableChecks", 3);
        int interval = (int) request.number("interval", 4);
        int stride = Math.max(1, (int) request.number("stride", 2));
        // Some scenes never settle -- an animated water texture cycles forever.
        // bestEffort waits as long as it is given, reports how much movement is
        // left, and lets the script carry on rather than failing the run.
        boolean bestEffort = request.number("bestEffort", 0) != 0;

        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeout);
        int[] previous = null;
        int stable = 0;
        int lastDelta = -1;

        while (System.nanoTime() < deadline) {
            long target = FrameCounter.frame() + interval;
            while (FrameCounter.frame() < target && System.nanoTime() < deadline) {
                if (!sleep(5)) {
                    return TestProtocol.Response.error(request, "Interrupted while waiting.");
                }
            }

            int[] current = onClientValue(() -> ClientScene.sampleFrame(stride), timeout);
            if (current == null) {
                return TestProtocol.Response.error(request,
                        "Could not sample the framebuffer.");
            }

            if (previous != null) {
                lastDelta = ClientScene.worstChannelDelta(previous, current);
                stable = (lastDelta >= 0 && lastDelta <= tolerance) ? stable + 1 : 0;
                if (stable >= required) {
                    return TestProtocol.Response.ok(request,
                            "Frame stable within " + tolerance + " after "
                                    + required + " checks.",
                            Map.of("lastDelta", lastDelta));
                }
            }
            previous = current;
        }

        String detail = "Frame never settled within " + tolerance + " over " + timeout
                + " ms; last frame-to-frame delta was " + lastDelta
                + ". This scene is animated -- give it a per-scene tolerance "
                + "or mask the moving region.";

        return bestEffort
                ? TestProtocol.Response.ok(request, "Best effort: " + detail,
                        Map.of("lastDelta", lastDelta, "settled", false))
                : TestProtocol.Response.timeout(request, detail,
                        Map.of("lastDelta", lastDelta, "settled", false));
    }

    private TestProtocol.Response capture(TestProtocol.Request request, long timeout) {
        String id = request.string("id", null);
        if (id == null || id.isBlank()) {
            return TestProtocol.Response.error(request, "capture needs an 'id'.");
        }
        if (!id.matches("[A-Za-z0-9._-]+")) {
            return TestProtocol.Response.error(request,
                    "capture id must be letters, digits, dot, dash or underscore.");
        }

        // A screen covering the world is the quietest way to capture the wrong
        // thing: the pause menu blurs the scene behind it and nothing reports
        // an error. Refuse by default, and let a scene that wants a screen say
        // so explicitly.
        if (request.number("requireNoScreen", 1) != 0
                && Boolean.TRUE.equals(onClientValue(ClientScene::hasScreenOpen, timeout))) {
            return TestProtocol.Response.error(request,
                    "A screen is covering the world, so this capture would be of the screen "
                            + "rather than the scene. Run stay-focused first, or pass "
                            + "requireNoScreen=0 if the screen is the subject.");
        }

        Path target = run.sceneDirectory(id).resolve("actual.png");
        TestProtocol.Response result = onClient(request, timeout, () -> {
            Minecraft mc = Minecraft.getInstance();
            try (NativeImage image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
                Files.createDirectories(target.getParent());
                image.writeToFile(target);
                return null;
            } catch (Exception e) {
                return "Screenshot failed: " + e;
            }
        });

        if (result.status() != TestProtocol.Status.OK) {
            return result;
        }

        run.addScene(id, target, FrameCounter.tick(), FrameCounter.frame());
        return TestProtocol.Response.ok(request, "Captured " + id + ".",
                Map.of("path", target.toAbsolutePath().toString()));
    }

    private TestProtocol.Response writeManifest(TestProtocol.Request request) {
        Path manifest = run.writeManifest(reportSupplier.get(), validationSupplier.get());
        if (manifest == null) {
            return TestProtocol.Response.error(request, "The manifest could not be written.");
        }
        return TestProtocol.Response.ok(request, "Manifest written.", Map.of(
                "runId", run.runId(),
                "manifest", manifest.toAbsolutePath().toString(),
                "directory", run.directory().toAbsolutePath().toString(),
                "scenes", run.scenes().size()));
    }

    /**
     * Run the compute shader and check it against the CPU.
     *
     * <p>Runs off the client thread. It submits GPU work and waits on a fence,
     * which would stall rendering for as long as it takes if it ran on the
     * render thread -- and the whole point of this mod is not to.
     */
    private TestProtocol.Response computeSelfTest(TestProtocol.Request request) {
        VulkanContext context = vulkanSupplier.get();
        ComputeSelfTest.Result result = ComputeSelfTest.run(context);

        if (!result.passed()) {
            return TestProtocol.Response.error(request, result.detail(), result);
        }
        if (result.leakedAllocations() > 0) {
            return TestProtocol.Response.error(request,
                    result.detail() + " But " + result.leakedAllocations()
                            + " device memory allocation(s) were left behind.", result);
        }
        return TestProtocol.Response.ok(request, result.detail(), result);
    }

    /**
     * Show or hide Vulkan output.
     *
     * <p>Not a renderer swap. Minecraft still draws itself with OpenGL; what
     * this turns on is a Vulkan-rendered image copied onto the screen through
     * the bridge. Replacing Minecraft's own rendering is the graphics
     * integration phase, and saying so plainly here is better than a command
     * that sounds like it did more than it did.
     */
    private TestProtocol.Response setRenderer(TestProtocol.Request request, long timeout) {
        String renderer = request.string("renderer", null);
        if (renderer == null) {
            return TestProtocol.Response.error(request,
                    "set-renderer needs 'renderer' to be vulkan or opengl.");
        }

        VulkanBridge bridge = bridgeSupplier.get();
        if (bridge == null) {
            return TestProtocol.Response.error(request,
                    "The Vulkan bridge is not ready; client setup has not finished.");
        }

        return switch (renderer.toLowerCase(java.util.Locale.ROOT)) {
            case "vulkan" -> {
                int width = (int) request.number("width",
                        com.novacraftshader.graphics.TestScene.WIDTH);
                int height = (int) request.number("height",
                        com.novacraftshader.graphics.TestScene.HEIGHT);
                TestProtocol.Response result =
                        onClient(request, timeout, () -> bridge.enable(width, height));
                yield result.status() == TestProtocol.Status.OK
                        ? TestProtocol.Response.ok(request,
                                "Vulkan output is on screen (" + bridge.describe()
                                        + "), copied through host memory. Minecraft itself "
                                        + "still renders with OpenGL.",
                                Map.of("renderer", "vulkan", "image", bridge.describe()))
                        : result;
            }
            case "opengl" -> {
                bridge.disable();
                yield TestProtocol.Response.ok(request,
                        "Vulkan output hidden; only Minecraft's own OpenGL rendering remains.",
                        Map.of("renderer", "opengl"));
            }
            default -> TestProtocol.Response.error(request,
                    "Unknown renderer '" + renderer + "'; expected vulkan or opengl.");
        };
    }

    /**
     * Report whether Vulkan and OpenGL can share memory here, and what the
     * copy currently costs.
     *
     * <p>Runs on the render thread: the OpenGL side can only be asked where the
     * context is current.
     */
    /**
     * Measure frame times over a fixed window and write the numbers down.
     *
     * <p>This is the instrument the Metal plan's performance claim will be
     * judged by, so it produces exactly the metrics that plan names as gates:
     * average FPS, 1% low, frame time percentiles, hitch count. The same
     * command, unchanged, will measure the OpenGL baseline today and any
     * future backend later -- comparability is the point.
     *
     * <p>The caller is responsible for the scene being representative and
     * steady (vsync off, framerate uncapped, camera fixed) before calling.
     * Warm-up happens here so that pipeline compilation and chunk upload
     * spikes from scene setup do not land in the measurement.
     */
    private TestProtocol.Response benchmark(TestProtocol.Request request) {
        String id = request.string("id", null);
        if (id == null) {
            return TestProtocol.Response.error(request, "benchmark needs an 'id'.");
        }
        long warmupMs = (long) request.number("warmupMs", 3_000);
        long durationMs = (long) request.number("durationMs", 10_000);
        if (durationMs < 1_000 || durationMs > 120_000) {
            return TestProtocol.Response.error(request,
                    "durationMs must be between 1000 and 120000.");
        }

        try {
            Thread.sleep(warmupMs);
            FrameTimeRecorder.start();
            Thread.sleep(durationMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return TestProtocol.Response.error(request, "Benchmark interrupted.");
        }

        Map<String, Object> stats = FrameTimeRecorder.stop();
        if (stats == null) {
            return TestProtocol.Response.error(request,
                    "Fewer than two frames rendered during the window. Is the game "
                            + "minimised or the render thread stalled?");
        }

        // Everything needed to know whether two benchmark files are comparable.
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("id", id);
        report.put("stats", stats);
        Minecraft mc = Minecraft.getInstance();
        Map<String, Object> conditions = new LinkedHashMap<>();
        conditions.put("width", mc.getWindow().getWidth());
        conditions.put("height", mc.getWindow().getHeight());
        conditions.put("renderDistance", mc.options.renderDistance().get());
        conditions.put("vsync", mc.options.enableVsync().get());
        conditions.put("framerateLimit", mc.options.framerateLimit().get());
        conditions.put("graphics", String.valueOf(mc.options.graphicsMode().get()));
        SodiumIntegration.Survey sodium = SodiumIntegration.survey();
        conditions.put("sodium", sodium.rawVersion() == null ? "absent" : sodium.rawVersion());
        conditions.put("renderPathIntercepting",
                com.novacraftshader.graphics.RenderPath.isIntercepting());
        conditions.put("suppressedPasses",
                com.novacraftshader.graphics.RenderPath.report().suppressedPasses());
        report.put("conditions", conditions);

        try {
            Path directory = run.directory().resolve("benchmarks");
            Files.createDirectories(directory);
            Path file = directory.resolve(id + ".json");
            Files.writeString(file, new com.google.gson.GsonBuilder().setPrettyPrinting()
                    .create().toJson(report));
            report.put("file", file.toAbsolutePath().toString());
        } catch (Exception e) {
            return TestProtocol.Response.error(request,
                    "Benchmark ran but the report could not be written: " + e);
        }

        return TestProtocol.Response.ok(request,
                stats.get("avgFps") + " fps average, " + stats.get("onePercentLowFps")
                        + " fps 1% low over " + stats.get("frames") + " frames.", report);
    }

    private TestProtocol.Response dumpInterop(TestProtocol.Request request, long timeout) {
        VulkanContext context = vulkanSupplier.get();
        VulkanBridge bridge = bridgeSupplier.get();

        InteropCapabilities.Report report =
                onClientValue(() -> InteropCapabilities.query(context), timeout);
        if (report == null) {
            return TestProtocol.Response.error(request,
                    "Could not query the OpenGL side; the render thread did not answer.");
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("interop", report);
        data.put("bridgeTimings", bridge == null ? null : bridge.timings());

        return TestProtocol.Response.ok(request, report.reason(), data);
    }

    /**
     * What the Sodium compatibility matrix says about the installed Sodium.
     *
     * <p>Surveyed on demand rather than returning the startup result, so that a
     * test can see the anchor check itself run. It touches no game state and
     * needs no render thread, so there is nothing to schedule.
     */
    private TestProtocol.Response dumpSodium(TestProtocol.Request request) {
        SodiumIntegration.Survey survey = SodiumIntegration.survey();

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("survey", survey);
        data.put("matrix", SodiumAdapters.known().stream()
                .map(adapter -> Map.of(
                        "name", adapter.name(),
                        "points", adapter.points().stream()
                                .map(SodiumIntegrationPoint::label).toList(),
                        "anchors", adapter.anchors().stream()
                                .map(SodiumAnchor::describe).toList()))
                .toList());

        return TestProtocol.Response.ok(request, survey.summary(), data);
    }

    /**
     * What Minecraft's terrain renderer has handed to the interception point.
     *
     * <p>Answers three different things with the same command, which is why it
     * is worth having: whether the mixins were applied at all, whether they are
     * being reached, and which passes went through them. "Applied but never
     * reached" is the interesting case -- it means something else owns terrain
     * rendering.
     */
    private TestProtocol.Response dumpRenderPath(TestProtocol.Request request) {
        if (request.number("reset", 0) != 0) {
            RenderPath.resetCounts();
        }
        RenderPath.Report report = RenderPath.report();
        return TestProtocol.Response.ok(request, report.summary(), report);
    }

    /**
     * Withhold a terrain pass from Minecraft's renderer.
     *
     * <p>Nothing draws in its place, so the geometry disappears. That is the
     * check: a pass that can be made to vanish is a pass a Vulkan renderer
     * could take, and one that cannot be is a seam that only looked like one.
     */
    private TestProtocol.Response suppressPass(TestProtocol.Request request, long timeout) {
        if (!RenderPath.isIntercepting()) {
            return TestProtocol.Response.unsupported(request,
                    "The render mixins were not applied this launch, so no pass can be "
                            + "withheld. Relaunch with -Dnovacraftshader.render.intercept=true.");
        }

        String pass = request.string("pass", null);
        if (pass == null) {
            RenderPath.clearSuppression();
            return TestProtocol.Response.ok(request, "All passes handed back to Minecraft.",
                    RenderPath.report());
        }

        boolean withhold = request.number("withhold", 1) != 0;
        RenderPath.suppress(pass, withhold);

        // Let a few frames go by, so the caller can capture straight afterwards
        // and see the effect rather than the frame before it.
        TestProtocol.Response settled = waitFrames(new TestProtocol.Request(
                request.protocol(), request.id(), request.token(), request.command(),
                Map.of("count", 3), timeout), timeout);
        if (settled.status() != TestProtocol.Status.OK) {
            return settled;
        }

        return TestProtocol.Response.ok(request,
                (withhold ? "Withholding '" : "Handed back '") + pass + "'.",
                RenderPath.report());
    }

    /**
     * Present Vulkan output into a CAMetalLayer inside the game window.
     *
     * <p>The in-game successor to {@code set-renderer vulkan}: same image, but
     * through Metal presentation instead of a host-memory round trip into a GL
     * texture. {@code enable=1} attaches and starts, {@code enable=0} removes,
     * no argument reports.
     */
    private TestProtocol.Response metalOverlay(TestProtocol.Request request, long timeout) {
        MetalLayerBridge bridge = metalBridgeSupplier.get();
        if (bridge == null) {
            return TestProtocol.Response.error(request, "The Metal bridge has not started.");
        }

        double enable = request.number("enable", -1);
        if (enable < 0) {
            return TestProtocol.Response.ok(request, "Metal overlay status.", bridge.report());
        }

        if (enable == 0) {
            TestProtocol.Response done = onClient(request, timeout, () -> {
                bridge.disable();
                return null;
            });
            return done.status() != TestProtocol.Status.OK ? done
                    : TestProtocol.Response.ok(request, "Metal overlay removed.", bridge.report());
        }

        int width = (int) request.number("width", 480);
        int height = (int) request.number("height", 270);
        TestProtocol.Response done = onClient(request, timeout,
                () -> bridge.enable(width, height));
        return done.status() != TestProtocol.Status.OK ? done
                : TestProtocol.Response.ok(request,
                        "Vulkan output presenting through CAMetalLayer inside the game window.",
                        bridge.report());
    }

    /**
     * Report the Vulkan-window mode: whether the game window was created
     * without GL, where the shadow context lives, and what the presenter has
     * put on screen. Read-only -- the swap is a launch-time decision.
     */
    private TestProtocol.Response windowMode(TestProtocol.Request request) {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("requested", com.novacraftshader.integration.VulkanWindowMode.isRequested());
        report.put("active", com.novacraftshader.integration.VulkanWindowMode.isActive());
        report.put("shadowWindow", com.novacraftshader.integration.VulkanWindowMode.shadowWindow());
        report.put("flips", com.novacraftshader.integration.VulkanWindowMode.flipCount());
        report.put("vsyncRequested",
                com.novacraftshader.integration.VulkanWindowMode.isVsyncRequested());
        report.put("backend", com.novacraftshader.DevMode.windowBackend());
        com.novacraftshader.integration.MetalPresenter metal =
                com.novacraftshader.integration.VulkanWindowMode.metalPresenter();
        if (metal != null) {
            report.put("presenter", metal.report());
        } else {
            com.novacraftshader.integration.WindowVulkanPresenter presenter =
                    com.novacraftshader.integration.VulkanWindowMode.presenter();
            report.put("presenter", presenter == null ? null : presenter.report());
        }
        return TestProtocol.Response.ok(request, "Vulkan window mode status.", report);
    }

    private TestProtocol.Response dumpCapabilities(TestProtocol.Request request) {
        CapabilityReport report = reportSupplier.get();
        if (report == null) {
            return TestProtocol.Response.error(request,
                    "No capability report yet; client setup has not run.");
        }
        return TestProtocol.Response.ok(request, "Capability report.", report);
    }

    private TestProtocol.Response dumpValidation(TestProtocol.Request request) {
        ValidationMessageCollector collector = validationSupplier.get();
        if (collector == null) {
            return TestProtocol.Response.ok(request,
                    "Validation messaging is not running; there is nothing to report.",
                    Map.of("messages", List.of(), "failures", 0));
        }

        List<ValidationMessage> messages = collector.messages();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("messages", messages);
        data.put("failures", collector.failures().size());
        return TestProtocol.Response.ok(request,
                messages.size() + " validation message(s).", data);
    }

    private TestProtocol.Response shutdown(TestProtocol.Request request) {
        // Finalize the manifest first: after stop() there is no chance to.
        run.writeManifest(reportSupplier.get(), validationSupplier.get());

        // Reply before stopping, or the client sees a dropped connection and
        // cannot tell an orderly exit from a crash.
        Minecraft.getInstance().execute(() -> Minecraft.getInstance().stop());
        return TestProtocol.Response.ok(request, "Shutdown requested.",
                Map.of("runId", run.runId(),
                        "directory", run.directory().toAbsolutePath().toString()));
    }

    // ---- helpers ----

    /**
     * Run a server command through the integrated server.
     *
     * @param command the command text, without a leading slash
     */
    private TestProtocol.Response serverCommand(TestProtocol.Request request,
                                                long timeout,
                                                String command) {
        return onClient(request, timeout, () -> {
            IntegratedServer server = Minecraft.getInstance().getSingleplayerServer();
            if (server == null) {
                return "No integrated server; load a single-player world first.";
            }
            // Hand it to the server thread: command execution touches world
            // state that the client thread must not write to.
            server.execute(() -> server.getCommands()
                    .performPrefixedCommand(server.createCommandSourceStack(), command));
            return null;
        });
    }

    /**
     * Run work on the client thread and return its value.
     *
     * @return the value, or null if it failed or timed out
     */
    private <T> T onClientValue(Supplier<T> work, long timeout) {
        CompletableFuture<T> future = new CompletableFuture<>();
        Minecraft.getInstance().execute(() -> {
            try {
                future.complete(work.get());
            } catch (Throwable t) {
                future.complete(null);
            }
        });
        try {
            return future.get(timeout, TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            return null;
        }
    }

    /** Sleep, returning false if the wait was interrupted. */
    private static boolean sleep(long millis) {
        try {
            Thread.sleep(millis);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * Run work on the client thread and wait for it.
     *
     * @param work returns null on success, or the reason it failed
     */
    private TestProtocol.Response onClient(TestProtocol.Request request,
                                           long timeout,
                                           Supplier<String> work) {
        CompletableFuture<String> future = new CompletableFuture<>();
        Minecraft.getInstance().execute(() -> {
            try {
                future.complete(work.get());
            } catch (Throwable t) {
                future.complete("Threw on the client thread: " + t);
            }
        });

        try {
            String failure = future.get(timeout, TimeUnit.MILLISECONDS);
            return failure == null
                    ? TestProtocol.Response.ok(request, "Done.")
                    : TestProtocol.Response.error(request, failure);
        } catch (TimeoutException e) {
            return TestProtocol.Response.timeout(request,
                    "The client thread did not run the work within " + timeout + " ms.");
        } catch (Exception e) {
            return TestProtocol.Response.error(request, "Waiting failed: " + e);
        }
    }

    /**
     * Poll a condition from this thread until it holds or time runs out.
     *
     * <p>Never blocks the client thread, which is the whole point: the
     * conditions being waited on can only become true if the game keeps running.
     */
    private TestProtocol.Response poll(TestProtocol.Request request,
                                       long timeout,
                                       String what,
                                       Supplier<Boolean> condition) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeout);
        while (System.nanoTime() < deadline) {
            try {
                if (Boolean.TRUE.equals(condition.get())) {
                    return TestProtocol.Response.ok(request, "Waited for " + what + ".");
                }
            } catch (Throwable ignored) {
                // The game is mid-transition; try again on the next poll.
            }
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return TestProtocol.Response.error(request, "Interrupted while waiting.");
            }
        }
        return TestProtocol.Response.timeout(request,
                "Timed out after " + timeout + " ms waiting for " + what + ".");
    }
}
