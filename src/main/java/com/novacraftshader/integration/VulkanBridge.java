package com.novacraftshader.integration;

import com.mojang.blaze3d.platform.NativeImage;
import com.novacraftshader.core.RenderTarget;
import com.novacraftshader.core.VulkanContext;
import com.novacraftshader.graphics.SceneRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Gets Vulkan-rendered pixels onto Minecraft's screen.
 *
 * <p>This is the piece everything in the graphics integration phase depends on,
 * and the reason it is not simply "draw with Vulkan instead": Minecraft's window
 * was created with an OpenGL context. A Vulkan swapchain needs a window created
 * with no client API, so there is no surface to present to without taking the
 * window away from the game. The image has to arrive some other way.
 *
 * <p>The route taken here is the one the project plan asks for first: copy
 * through host memory. Vulkan renders offscreen, the result is read back to the
 * CPU, and it is uploaded as an ordinary Minecraft texture. That is the slow
 * option — two copies and a synchronisation point per image — and it is
 * deliberate. It works on every device with no extensions, which makes it the
 * right thing to establish correctness against before anything faster is
 * attempted.
 *
 * <p>The faster routes, in the order they should be tried:
 *
 * <ol>
 *   <li>{@code VK_KHR_external_memory} with the matching GL extension, so both
 *       APIs address one allocation and nothing is copied. Needs capability
 *       checks per platform, and on macOS goes through Metal.</li>
 *   <li>Once Minecraft is drawn by Vulkan, no bridge at all.</li>
 * </ol>
 *
 * <p>Rendering happens once when the bridge is enabled, not per frame. A
 * readback stalls the GPU and a per-frame stall would say more about this
 * bridge than about anything being measured.
 */
public final class VulkanBridge {

    private static final Logger LOGGER = LoggerFactory.getLogger(VulkanBridge.class);

    private static final ResourceLocation TEXTURE =
            ResourceLocation.fromNamespaceAndPath("novacraftshader", "vulkan_scene");

    /** Where the image is drawn, in GUI-scaled pixels from the top left. */
    private static final int MARGIN = 8;

    private final VulkanContext context;

    private DynamicTexture texture;
    private int textureWidth;
    private int textureHeight;
    private volatile boolean enabled;

    /** Where the time goes, so an optimisation is aimed at what is actually slow. */
    private volatile Timings timings;

    public VulkanBridge(VulkanContext context) {
        this.context = context;
    }

    /** Start drawing the overlay on the game event bus. */
    public void register(IEventBus gameBus) {
        gameBus.addListener(this::onRenderGui);
    }

    /** Whether Vulkan output is currently being shown. */
    public boolean isEnabled() {
        return enabled;
    }

    /** The size of the image being shown, or null when there is none. */
    public String describe() {
        return texture == null ? "no image" : textureWidth + "x" + textureHeight;
    }

    /**
     * How long each stage of the last bridge run took.
     *
     * @param renderAndReadbackMs Vulkan drawing plus the copy back to host memory
     * @param convertMs           rearranging the pixels into Minecraft's layout
     * @param uploadMs            handing them to OpenGL
     * @param pixels              how many pixels were moved
     */
    public record Timings(long renderAndReadbackMs, long convertMs, long uploadMs, int pixels) {

        public long totalMs() {
            return renderAndReadbackMs + convertMs + uploadMs;
        }
    }

    /** Timings from the last run, or null if it has not run. */
    public Timings timings() {
        return timings;
    }

    /**
     * Render with Vulkan and show the result.
     *
     * <p>Must run on the render thread: the upload is an OpenGL call.
     *
     * @return null on success, or the reason it failed
     */
    public String enable() {
        return enable(com.novacraftshader.graphics.TestScene.WIDTH,
                com.novacraftshader.graphics.TestScene.HEIGHT);
    }

    /**
     * Render at a given size and show the result.
     *
     * @param width  pixels across
     * @param height pixels down
     */
    public String enable(int width, int height) {
        if (context == null || context.selectedDevice() == null) {
            return "Vulkan is unavailable: " + (context == null ? "no context" : context.detail());
        }

        RenderTarget.Mode mode = RenderTarget.chooseMode(context.selectedDevice());

        long started = System.nanoTime();
        SceneRenderer.Image image = SceneRenderer.render(context, mode, width, height);
        long rendered = System.nanoTime();
        if (image == null) {
            return "Vulkan rendering failed; see the log.";
        }

        try {
            upload(image, rendered - started);
        } catch (Throwable t) {
            LOGGER.error("Could not upload the Vulkan image", t);
            return "Uploading the Vulkan image to OpenGL failed: " + t;
        }

        enabled = true;
        Timings measured = timings;
        LOGGER.info("Vulkan output is on screen: {}x{} via {}, through host memory "
                        + "({} ms render+readback, {} ms convert, {} ms upload)",
                image.width(), image.height(), mode,
                measured.renderAndReadbackMs(), measured.convertMs(), measured.uploadMs());
        return null;
    }

    /** Stop showing the overlay. Minecraft's own rendering is untouched either way. */
    public void disable() {
        enabled = false;
        LOGGER.info("Vulkan output hidden; Minecraft continues on OpenGL as it always did");
    }

    /** Release the texture. */
    public void close() {
        enabled = false;
        if (texture != null) {
            Minecraft.getInstance().getTextureManager().release(TEXTURE);
            texture.close();
            texture = null;
        }
    }

    // ---- internals ----

    /**
     * Copy the rendered pixels into a Minecraft texture.
     *
     * <p>Vulkan wrote {@code R8G8B8A8_UNORM}, which is red first in memory.
     * NativeImage packs a pixel as a little-endian int, so the same bytes read
     * back as {@code 0xAABBGGRR} -- the channels have to be assembled in that
     * order rather than the one the format name suggests.
     */
    private void upload(SceneRenderer.Image image, long renderNanos) {
        if (texture == null || textureWidth != image.width()
                || textureHeight != image.height()) {
            if (texture != null) {
                Minecraft.getInstance().getTextureManager().release(TEXTURE);
                texture.close();
            }
            texture = new DynamicTexture(image.width(), image.height(), false);
            Minecraft.getInstance().getTextureManager().register(TEXTURE, texture);
            textureWidth = image.width();
            textureHeight = image.height();
        }

        NativeImage pixels = texture.getPixels();
        if (pixels == null) {
            throw new IllegalStateException("The dynamic texture has no backing image");
        }

        long convertStart = System.nanoTime();
        byte[] rgba = image.rgba();
        for (int y = 0; y < image.height(); y++) {
            for (int x = 0; x < image.width(); x++) {
                int offset = (y * image.width() + x) * 4;
                int red = rgba[offset] & 0xFF;
                int green = rgba[offset + 1] & 0xFF;
                int blue = rgba[offset + 2] & 0xFF;
                int alpha = rgba[offset + 3] & 0xFF;
                pixels.setPixelRGBA(x, y, (alpha << 24) | (blue << 16) | (green << 8) | red);
            }
        }
        long convertEnd = System.nanoTime();

        texture.upload();
        long uploadEnd = System.nanoTime();

        timings = new Timings(
                renderNanos / 1_000_000,
                (convertEnd - convertStart) / 1_000_000,
                (uploadEnd - convertEnd) / 1_000_000,
                image.width() * image.height());
    }

    private void onRenderGui(RenderGuiEvent.Post event) {
        if (!enabled || texture == null) {
            return;
        }

        GuiGraphics graphics = event.getGuiGraphics();
        graphics.blit(TEXTURE, MARGIN, MARGIN, 0, 0.0f, 0.0f,
                textureWidth, textureHeight, textureWidth, textureHeight);
    }
}
