package com.novacraftshader.integration;

import com.novacraftshader.graphics.SkyGrid;
import com.novacraftshader.metal.MetalBridge;
import com.novacraftshader.platform.MacObjC;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWNativeCocoa;
import org.lwjgl.system.MemoryUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.IntBuffer;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The Native Metal backend's first replayed pass (unified plan B3).
 *
 * <p>Draws the same screen-space sky the Vulkan presenter draws -- same
 * {@link SkyGrid}, same camera rays, same colours -- but through the native
 * bridge: an MSL pipeline, a shared-storage {@code MTLBuffer} the grid is
 * written into each frame, and one render encoder per frame ending in
 * {@code presentDrawable}. MoltenVK is nowhere in this path; the point is to
 * prove the encoder replay works end to end before terrain follows.
 *
 * <p>Presentation discipline carries over from the Vulkan presenter where it
 * applies: {@code displaySyncEnabled} off so {@code nextDrawable} does not
 * pace the game, present pacing when vsync is asked for, resize by per-frame
 * size polling. Depth, mirrors and the other passes stay on the Vulkan
 * backend until the Metal encoder surface grows to carry them.
 */
public final class MetalPresenter {

    private static final Logger LOGGER = LoggerFactory.getLogger(MetalPresenter.class);

    private static final int FAILURE_LIMIT = 10;

    private boolean initialized;
    private boolean broken;
    private long metalLayer;
    private long skyPipeline;
    private long vertexBuffer;
    private long vertexContents;
    private final float[] gridFloats = new float[SkyGrid.FLOAT_COUNT];
    private int layerWidth;
    private int layerHeight;
    private float layerScale = 1f;

    private int consecutiveFailures;
    private volatile String lastError;
    private long presented;
    private long skipped;
    private long lastPresentNanos;
    private long refreshIntervalNanos;

    /** One game frame. Render thread only, via {@link VulkanWindowMode#flip}. */
    public void frame() {
        if (broken) {
            return;
        }
        String failure;
        try {
            failure = frameOnce();
        } catch (Throwable t) {
            LOGGER.error("The Metal presenter threw", t);
            failure = t.toString();
        }
        if (failure == null) {
            presented++;
            consecutiveFailures = 0;
            return;
        }
        if (failure.isEmpty()) {
            skipped++;
            return;
        }
        lastError = failure;
        consecutiveFailures++;
        if (consecutiveFailures >= FAILURE_LIMIT) {
            broken = true;
            LOGGER.error("Metal presenter: {} consecutive failures, last: {}. "
                    + "The window stops updating; the game keeps running on the "
                    + "shadow GL context.", FAILURE_LIMIT, failure);
            VulkanWindowMode.recordFailure(failure);
        }
    }

    public Map<String, Object> report() {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("backend", "metal");
        report.put("initialized", initialized);
        report.put("broken", broken);
        report.put("presentedFrames", presented);
        report.put("skippedFrames", skipped);
        report.put("surfaceSize", initialized
                ? Math.round(layerWidth * layerScale) + "x"
                        + Math.round(layerHeight * layerScale)
                : null);
        report.put("lastError", lastError);
        return report;
    }

    /** Release native objects. Render thread only. */
    public void close() {
        if (vertexBuffer != 0) {
            MetalBridge.release(vertexBuffer);
            vertexBuffer = 0;
        }
        if (skyPipeline != 0) {
            MetalBridge.release(skyPipeline);
            skyPipeline = 0;
        }
        if (metalLayer != 0) {
            MacObjC.send(metalLayer, MacObjC.sel("removeFromSuperlayer"));
            MacObjC.send(metalLayer, MacObjC.sel("release"));
            metalLayer = 0;
        }
        initialized = false;
    }

    // ---- per frame ----

    private String frameOnce() {
        long window = VulkanWindowMode.visibleWindow();
        if (window == 0) {
            return "";
        }

        int width;
        int height;
        float scale;
        try (org.lwjgl.system.MemoryStack stack =
                     org.lwjgl.system.MemoryStack.stackPush()) {
            IntBuffer pWidth = stack.mallocInt(1);
            IntBuffer pHeight = stack.mallocInt(1);
            GLFW.glfwGetWindowSize(window, pWidth, pHeight);
            width = pWidth.get(0);
            height = pHeight.get(0);
            java.nio.FloatBuffer pScale = stack.mallocFloat(1);
            java.nio.FloatBuffer pScaleY = stack.mallocFloat(1);
            GLFW.glfwGetWindowContentScale(window, pScale, pScaleY);
            scale = Math.max(1f, pScale.get(0));
        }
        if (width <= 0 || height <= 0) {
            return "";
        }

        if (!initialized) {
            String failure = initialize(window, width, height, scale);
            if (failure != null) {
                return failure;
            }
        } else if (width != layerWidth || height != layerHeight
                || scale != layerScale) {
            MacObjC.sendRect(metalLayer, MacObjC.sel("setFrame:"), 0, 0, width, height);
            MacObjC.sendDouble(metalLayer, MacObjC.sel("setContentsScale:"), scale);
            MacObjC.sendSize(metalLayer, MacObjC.sel("setDrawableSize:"),
                    width * (double) scale, height * (double) scale);
            layerWidth = width;
            layerHeight = height;
            layerScale = scale;
        }

        // Pace presents to the refresh rate unconditionally: the screen shows
        // no more either way, and presenting faster starves the drawable pool
        // and turns nextDrawable into an intermittent block (measured as
        // 1% low 8.5 fps on the game thread).
        if (refreshIntervalNanos == 0) {
            org.lwjgl.glfw.GLFWVidMode mode = GLFW.glfwGetVideoMode(
                    GLFW.glfwGetPrimaryMonitor());
            int refresh = mode == null ? 60 : Math.max(30, mode.refreshRate());
            refreshIntervalNanos = 1_000_000_000L / refresh;
        }
        long now = System.nanoTime();
        if (now - lastPresentNanos < refreshIntervalNanos) {
            return "";
        }
        lastPresentNanos = now;

        writeSkyVertices(width, height);
        if (!MetalBridge.encodeSkyFrame(metalLayer, skyPipeline, vertexBuffer,
                SkyGrid.VERTEX_COUNT)) {
            return "";
        }
        return null;
    }

    private void writeSkyVertices(int width, int height) {
        Quaternionf rotation = new Quaternionf();
        float fov = 70f;
        float[] sky = {0.05f, 0.05f, 0.08f};
        float[] horizon = {0.05f, 0.05f, 0.08f};
        float[] below = {0.05f, 0.05f, 0.08f};

        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.level != null && mc.gameRenderer != null) {
            Camera camera = mc.gameRenderer.getMainCamera();
            rotation.set(camera.rotation());
            try {
                fov = mc.options.fov().get();
            } catch (Throwable ignored) {
                // The default stands if the option is unavailable this early.
            }
            Vec3 skyColor = mc.level.getSkyColor(camera.getPosition(),
                    mc.getTimer().getGameTimeDeltaPartialTick(false));
            sky = new float[]{(float) skyColor.x, (float) skyColor.y, (float) skyColor.z};
            float haze = Math.min(1f, 0.3f + (sky[0] + sky[1] + sky[2]) / 3f);
            horizon = new float[]{
                    sky[0] * 0.75f + 0.25f * haze,
                    sky[1] * 0.75f + 0.25f * haze,
                    sky[2] * 0.75f + 0.25f * haze};
            below = new float[]{sky[0] * 0.2f, sky[1] * 0.2f, sky[2] * 0.2f};
        }

        SkyGrid.build(gridFloats, rotation, fov, width / (float) height,
                sky, horizon, below);
        MemoryUtil.memFloatBuffer(vertexContents, SkyGrid.FLOAT_COUNT)
                .put(0, gridFloats);
    }

    // ---- setup ----

    private String initialize(long window, int width, int height, float scale) {
        if (!MetalBridge.ensureLoaded()) {
            return "The native Metal bridge did not load; see the log.";
        }

        long layerClass = MacObjC.classIn("com.apple.QuartzCore", "CAMetalLayer");
        if (layerClass == 0) {
            return "CAMetalLayer could not be resolved from QuartzCore.";
        }
        long nsWindow = GLFWNativeCocoa.glfwGetCocoaWindow(window);
        if (nsWindow == 0) {
            return "The game window has no NSWindow.";
        }
        long contentView = MacObjC.send(nsWindow, MacObjC.sel("contentView"));
        if (contentView == 0) {
            return "The game window has no content view.";
        }
        long backingLayer = MacObjC.send(contentView, MacObjC.sel("layer"));
        if (backingLayer == 0) {
            MacObjC.send(contentView, MacObjC.sel("setWantsLayer:"), 1L);
            backingLayer = MacObjC.send(contentView, MacObjC.sel("layer"));
            if (backingLayer == 0) {
                return "The content view has no backing layer to attach to.";
            }
        }

        metalLayer = MacObjC.allocInit(layerClass);
        if (metalLayer == 0) {
            return "CAMetalLayer could not be created.";
        }
        // Without a device the layer vends no drawables; MoltenVK does this
        // for its swapchains, here it is ours to do.
        MacObjC.send(metalLayer, MacObjC.sel("setDevice:"), MetalBridge.deviceHandle());
        MacObjC.send(metalLayer, MacObjC.sel("setDisplaySyncEnabled:"), 0L);
        MacObjC.send(metalLayer, MacObjC.sel("setAutoresizingMask:"), 18L);
        MacObjC.sendRect(metalLayer, MacObjC.sel("setFrame:"), 0, 0, width, height);
        MacObjC.sendDouble(metalLayer, MacObjC.sel("setContentsScale:"), scale);
        MacObjC.sendSize(metalLayer, MacObjC.sel("setDrawableSize:"),
                width * (double) scale, height * (double) scale);
        MacObjC.send(backingLayer, MacObjC.sel("addSublayer:"), metalLayer);

        skyPipeline = MetalBridge.skyPipeline();
        if (skyPipeline == 0) {
            return "The Metal sky pipeline did not compile; see the log.";
        }
        vertexBuffer = MetalBridge.createSharedBuffer(
                (long) SkyGrid.FLOAT_COUNT * Float.BYTES);
        if (vertexBuffer == 0) {
            return "The Metal vertex buffer could not be created.";
        }
        vertexContents = MetalBridge.bufferContents(vertexBuffer);

        layerWidth = width;
        layerHeight = height;
        layerScale = scale;
        initialized = true;
        LOGGER.info("Native Metal presenter up: {}x{} points at {}x scale. The game "
                + "window is now drawn by Metal, no MoltenVK in the path.",
                width, height, scale);
        return null;
    }
}
