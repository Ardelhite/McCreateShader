package com.novacraftshader.testing;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.logging.LogUtils;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.Screenshot;
import net.minecraft.client.GraphicsStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.Options;
import net.minecraft.client.ParticleStatus;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Client-side state a test scene needs pinned down.
 *
 * <p>Every method here runs on the client thread and returns null on success or
 * the reason it failed, which is the shape {@code TestCommands} expects.
 *
 * <p>The point of all of it is repeatability. A screenshot is only worth
 * comparing against yesterday's if the field of view, the GUI scale, the window
 * size, the cloud animation and the view bob were the same both times.
 */
final class ClientScene {

    private static final Logger LOGGER = LogUtils.getLogger();

    private ClientScene() {}

    /**
     * Enter a world, generating it first if it is not there yet.
     *
     * <p>Worlds are generated rather than committed. Minecraft's generation is
     * deterministic for a given seed and version, so a seed in a script file
     * reproduces the same terrain everywhere while keeping several megabytes of
     * region files out of the repository.
     *
     * <p>Idempotent on purpose: a scene script can start with this whether or
     * not a previous run already built the world.
     *
     * @param name  level directory name
     * @param seed  world seed
     * @param flat  superflat rather than normal terrain
     * @return null on success, or the reason it failed
     */
    static String createWorld(String name, long seed, boolean flat) {
        Minecraft mc = Minecraft.getInstance();

        if (mc.level != null) {
            return "A world is already loaded; disconnect first.";
        }
        if (mc.getLevelSource().levelExists(name)) {
            mc.createWorldOpenFlows().openWorld(name, () -> {});
            return null;
        }

        LevelSettings settings = new LevelSettings(
                name,
                GameType.CREATIVE,
                false,
                Difficulty.PEACEFUL,
                // Commands must be allowed: the whole scene is built with them.
                true,
                new GameRules(),
                WorldDataConfiguration.DEFAULT);

        // Structures off. They are placed deterministically, but they move the
        // interesting terrain around when a seed is reused across versions.
        WorldOptions options = new WorldOptions(seed, false, false);

        try {
            mc.createWorldOpenFlows().createFreshLevel(
                    name,
                    settings,
                    options,
                    registries -> flat
                            ? flatDimensions(registries)
                            : WorldPresets.createNormalWorldDimensions(registries),
                    mc.screen);
            return null;
        } catch (Exception e) {
            LOGGER.error("World creation failed", e);
            return "World creation failed: " + e;
        }
    }

    private static net.minecraft.world.level.levelgen.WorldDimensions flatDimensions(
            net.minecraft.core.RegistryAccess registries) {
        return registries
                .registryOrThrow(net.minecraft.core.registries.Registries.WORLD_PRESET)
                .getHolderOrThrow(WorldPresets.FLAT)
                .value()
                .createWorldDimensions();
    }

    /** Leave the current world and return to the title screen. */
    static String disconnect() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return null;
        }
        mc.level.disconnect();
        mc.disconnect();
        mc.setScreen(new TitleScreen());
        return null;
    }

    /**
     * Resize the window.
     *
     * <p>Image comparison is per-pixel, so the window has to be the same size
     * on every run. Done through GLFW because Minecraft only exposes resizing
     * as part of leaving fullscreen.
     */
    static String setResolution(int width, int height) {
        if (width < 320 || height < 240 || width > 7680 || height > 4320) {
            return "Resolution " + width + "x" + height + " is outside the supported range.";
        }
        Minecraft mc = Minecraft.getInstance();
        GLFW.glfwSetWindowSize(mc.getWindow().getWindow(), width, height);
        mc.resizeDisplay();
        return null;
    }

    /** Show or hide the HUD. */
    static String hideGui(boolean hide) {
        Minecraft.getInstance().options.hideGui = hide;
        return null;
    }

    /**
     * Close whatever screen is open and stop the game pausing when the window
     * loses focus.
     *
     * <p>Not optional for automated capture. A window that loses focus opens
     * the pause menu over the world and blurs everything behind it, so the next
     * screenshot is of the menu rather than the scene -- and nothing in the run
     * reports an error, because from the game's point of view nothing went
     * wrong. Two capture runs disagreed across the entire frame until this was
     * turned off.
     */
    static String stayFocused() {
        Minecraft mc = Minecraft.getInstance();
        mc.options.pauseOnLostFocus = false;
        if (mc.screen != null) {
            mc.setScreen(null);
        }
        return null;
    }

    /**
     * Click the respawn button a dead player cannot click for itself.
     *
     * <p>A test that kills the player -- deliberately or by accident -- would
     * otherwise be stuck: the death screen persists across rejoins, and no
     * other command can act on a dead player.
     */
    static String respawn() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) {
            return "No player; load a world first.";
        }
        if (!mc.player.isDeadOrDying()) {
            return null;
        }
        mc.player.respawn();
        mc.setScreen(null);
        return null;
    }

    /** Whether a screen is covering the world right now. */
    static boolean hasScreenOpen() {
        return Minecraft.getInstance().screen != null;
    }

    /**
     * Sample the current frame as packed pixels.
     *
     * <p>Used to tell whether the picture has stopped changing. Sampling every
     * {@code stride}-th pixel in each direction rather than all of them keeps
     * this cheap enough to run between frames; convergence shows up across the
     * whole image, so a quarter of the pixels answers the question.
     *
     * <p>Must run on the render thread.
     *
     * @param stride sample every stride-th pixel; 1 samples everything
     * @return packed pixel values, or null if there is no framebuffer
     */
    static int[] sampleFrame(int stride) {
        Minecraft mc = Minecraft.getInstance();
        try (NativeImage image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            int width = image.getWidth();
            int height = image.getHeight();
            int columns = (width + stride - 1) / stride;
            int rows = (height + stride - 1) / stride;

            int[] samples = new int[columns * rows];
            int index = 0;
            for (int y = 0; y < height; y += stride) {
                for (int x = 0; x < width; x += stride) {
                    samples[index++] = image.getPixelRGBA(x, y);
                }
            }
            return samples;
        } catch (Exception e) {
            LOGGER.warn("Frame sampling failed: {}", e.toString());
            return null;
        }
    }

    /**
     * The largest per-channel difference between two frame samples.
     *
     * @return the worst channel delta, or -1 if the samples are not comparable
     */
    static int worstChannelDelta(int[] before, int[] after) {
        if (before == null || after == null || before.length != after.length) {
            return -1;
        }
        int worst = 0;
        for (int i = 0; i < before.length; i++) {
            int a = before[i];
            int b = after[i];
            if (a == b) {
                continue;
            }
            for (int shift = 0; shift < 32; shift += 8) {
                int delta = Math.abs(((a >> shift) & 0xFF) - ((b >> shift) & 0xFF));
                if (delta > worst) {
                    worst = delta;
                }
            }
        }
        return worst;
    }

    /**
     * Apply rendering options by name.
     *
     * <p>Unknown keys are an error rather than a no-op: a typo in a scene
     * script would otherwise leave a source of non-determinism switched on and
     * the run would still report success.
     *
     * @param requested option name to value
     * @return null on success, or the reason it failed
     */
    static String setOptions(Map<String, Object> requested) {
        if (requested == null || requested.isEmpty()) {
            return "No options given.";
        }

        Options options = Minecraft.getInstance().options;
        Map<String, String> applied = new LinkedHashMap<>();

        for (Map.Entry<String, Object> entry : requested.entrySet()) {
            String key = entry.getKey();
            String value = String.valueOf(entry.getValue());
            String failure = apply(options, key, value);
            if (failure != null) {
                return failure;
            }
            applied.put(key, value);
        }

        LOGGER.info("Test scene options applied: {}", applied);
        return null;
    }

    private static String apply(Options options, String key, String value) {
        try {
            switch (key) {
                case "fov" -> set(options.fov(), intOf(value));
                case "guiScale" -> set(options.guiScale(), intOf(value));
                case "renderDistance" -> set(options.renderDistance(), intOf(value));
                case "simulationDistance" -> set(options.simulationDistance(), intOf(value));
                case "biomeBlendRadius" -> set(options.biomeBlendRadius(), intOf(value));
                case "mipmapLevels" -> set(options.mipmapLevels(), intOf(value));
                case "framerateLimit" -> set(options.framerateLimit(), intOf(value));
                case "gamma" -> set(options.gamma(), Double.parseDouble(value));
                case "entityDistanceScaling" ->
                        set(options.entityDistanceScaling(), Double.parseDouble(value));
                case "screenEffectScale" ->
                        set(options.screenEffectScale(), Double.parseDouble(value));
                case "fovEffectScale" -> set(options.fovEffectScale(), Double.parseDouble(value));
                case "ambientOcclusion" ->
                        set(options.ambientOcclusion(), Boolean.parseBoolean(value));
                case "entityShadows" -> set(options.entityShadows(), Boolean.parseBoolean(value));
                case "bobView" -> set(options.bobView(), Boolean.parseBoolean(value));
                case "enableVsync" -> set(options.enableVsync(), Boolean.parseBoolean(value));
                case "hideLightningFlash" ->
                        set(options.hideLightningFlash(), Boolean.parseBoolean(value));
                case "graphics" -> set(options.graphicsMode(),
                        GraphicsStatus.valueOf(value.toUpperCase(Locale.ROOT)));
                case "clouds" -> set(options.cloudStatus(),
                        CloudStatus.valueOf(value.toUpperCase(Locale.ROOT)));
                case "particles" -> set(options.particles(),
                        ParticleStatus.valueOf(value.toUpperCase(Locale.ROOT)));
                default -> {
                    return "Unknown option '" + key + "'. Known options: " + optionNames();
                }
            }
        } catch (IllegalArgumentException e) {
            return "Option '" + key + "' rejected value '" + value + "': " + e.getMessage();
        }
        return null;
    }

    private static <T> void set(OptionInstance<T> option, T value) {
        option.set(value);
    }

    /**
     * Parse an integer option value.
     *
     * <p>Values arrive as JSON numbers and come back out as doubles, so a
     * request for {@code fov=70} reaches here as {@code "70.0"}. Rounding
     * rather than rejecting keeps scene scripts readable.
     */
    private static int intOf(String value) {
        return (int) Math.round(Double.parseDouble(value));
    }

    static String optionNames() {
        return "fov, guiScale, renderDistance, simulationDistance, biomeBlendRadius, "
                + "mipmapLevels, framerateLimit, gamma, entityDistanceScaling, "
                + "screenEffectScale, fovEffectScale, ambientOcclusion, entityShadows, "
                + "bobView, enableVsync, hideLightningFlash, graphics, clouds, particles";
    }
}
