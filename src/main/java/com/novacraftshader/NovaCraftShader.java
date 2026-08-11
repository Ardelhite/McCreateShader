package com.novacraftshader;

import com.mojang.logging.LogUtils;
import com.novacraftshader.integration.NeoForgeLifecycle;
import com.novacraftshader.testing.FrameCounter;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import org.slf4j.Logger;

/**
 * Entry point for NovaCraftShader, a Vulkan / MoltenVK API for NeoForge.
 *
 * <p>The mod is client-only. It never touches Minecraft's OpenGL rendering: it
 * stands up an independent Vulkan context and exposes it to other mods. When
 * Vulkan is unavailable the mod degrades rather than preventing the game from
 * launching, so nothing here may throw during construction.
 */
@Mod(value = NovaCraftShader.MOD_ID, dist = Dist.CLIENT)
public final class NovaCraftShader {

    public static final String MOD_ID = "novacraftshader";

    private static final Logger LOGGER = LogUtils.getLogger();

    private final NeoForgeLifecycle lifecycle;

    public NovaCraftShader(IEventBus modBus, ModContainer container) {
        LOGGER.info("NovaCraftShader {} loading (dev={}, validation={})",
                container.getModInfo().getVersion(),
                DevMode.isDevBuild(),
                DevMode.isValidationRequested());

        lifecycle = new NeoForgeLifecycle(container);
        modBus.addListener(lifecycle::onClientSetup);

        // Frame and tick counts are what let a validation message name the
        // frame it came from and a screenshot be taken a fixed number of frames
        // into a scene.
        FrameCounter.register(NeoForge.EVENT_BUS);
    }

    /** The client lifecycle, which owns the capability report. */
    public NeoForgeLifecycle lifecycle() {
        return lifecycle;
    }
}
