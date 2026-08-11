package com.example.computesample;

import com.novacraftshader.api.ComputeException;
import com.novacraftshader.api.ComputeSession;
import com.novacraftshader.api.ComputeSupport;
import com.novacraftshader.api.NovaCraftShaderCompute;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A mod that uses NovaCraftShader's compute API and nothing else of it.
 *
 * <p>Exists to answer the question the API cannot answer about itself: is it
 * enough? Its compile classpath is the published API jar plus NeoForge, so a
 * reach into an internal class is a build failure rather than something noticed
 * later. Nothing in this package imports {@code com.novacraftshader.core},
 * {@code .platform}, {@code .diagnostics} or LWJGL.
 *
 * <p>It also demonstrates the shape every consumer should follow: ask whether
 * compute is available, carry on without it if not, and never make the game's
 * ability to start depend on a GPU feature.
 */
@Mod(value = ComputeSampleMod.MOD_ID, dist = Dist.CLIENT)
public final class ComputeSampleMod {

    public static final String MOD_ID = "ncscomputesample";

    private static final Logger LOGGER = LoggerFactory.getLogger(ComputeSampleMod.class);

    private static final int CELLS = 512;
    private static final int PASSES = 200;
    private static final float RATE = 0.5f;

    public ComputeSampleMod(IEventBus modBus, ModContainer container) {
        modBus.addListener(this::onClientSetup);
    }

    private void onClientSetup(FMLClientSetupEvent event) {
        event.enqueueWork(this::runSample);
    }

    private void runSample() {
        ComputeSupport support = NovaCraftShaderCompute.support();
        LOGGER.info("NovaCraftShader compute: {}", support);

        if (!support.isUsable()) {
            // The expected path on a machine without Vulkan. Nothing is broken;
            // there is simply no GPU compute to use, so the mod does without.
            LOGGER.info("Skipping the sample: {}", support.detail());
            return;
        }

        try (ComputeSession session = NovaCraftShaderCompute.open(MOD_ID)) {
            HeatDiffusion diffusion = new HeatDiffusion(session);
            try {
                LOGGER.info("Shader workgroup size: {}", diffusion.workgroupSize());

                float[] initial = new float[CELLS];
                initial[0] = 100.0f;
                initial[CELLS - 1] = 0.0f;

                long started = System.nanoTime();
                float[] result = diffusion.run(initial, PASSES, RATE);
                long elapsedMs = (System.nanoTime() - started) / 1_000_000;

                String problem = HeatDiffusion.check(initial, result);
                if (problem != null) {
                    LOGGER.error("The diffusion result is wrong: {}", problem);
                    return;
                }

                LOGGER.info("Ran {} diffusion passes over {} cells in {} ms on {}",
                        PASSES, CELLS, elapsedMs, support.deviceName());
                LOGGER.info("Profile: {} {} {} ... {} {} {}",
                        format(result[0]), format(result[1]), format(result[2]),
                        format(result[CELLS - 3]), format(result[CELLS - 2]),
                        format(result[CELLS - 1]));
                LOGGER.info("Session usage on the way out: {}", session.usage());

            } finally {
                diffusion.close();
            }

        } catch (ComputeException e) {
            // Worth logging loudly, but not worth stopping the game for. A mod
            // that cannot do its GPU work should still load.
            LOGGER.error("The compute sample failed", e);
        }
    }

    private static String format(float value) {
        return String.format("%.2f", value);
    }
}
