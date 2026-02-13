package com.novacraft.mixin.client;

import com.novacraft.client.render.terrain.ChunkRenderManager;
import com.novacraft.client.render.backend.GlStateManager41;
import com.novacraft.client.shader.pipeline.ShaderBridge;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.slf4j.Logger;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Hooks into LevelRenderer to:
 * - Profile terrain rendering time per frame
 * - Track draw calls and GL state changes
 * - Invalidate GL state cache when vanilla rendering runs
 * - Clear render manager on world reload
 */
@Mixin(LevelRenderer.class)
public class LevelRendererMixin {

    @Unique
    private static final Logger mccs$logger = LogUtils.getLogger();

    @Unique
    private static long mccs$renderStartNanos;

    @Unique
    private static final AtomicLong mccs$frameCount = new AtomicLong(0);

    @Unique
    private static final AtomicLong mccs$totalRenderNanos = new AtomicLong(0);

    @Unique
    private static long mccs$lastLogTime = 0;

    /**
     * Track rendering start time and invalidate our GL state cache
     * since vanilla code may have changed GL state.
     *
     * MC 1.21.1 signature: renderLevel(DeltaTracker, boolean, Camera, GameRenderer, LightTexture, Matrix4f, Matrix4f)
     */
    @Inject(method = "renderLevel", at = @At("HEAD"))
    private void mccs$onRenderLevelStart(DeltaTracker deltaTracker, boolean renderBlockOutline,
                                          Camera camera, GameRenderer gameRenderer,
                                          LightTexture lightTexture,
                                          Matrix4f frustumMatrix, Matrix4f projectionMatrix,
                                          CallbackInfo ci) {
        mccs$renderStartNanos = System.nanoTime();
        GlStateManager41.invalidateState();
    }

    /**
     * Track rendering end time and log statistics periodically.
     */
    @Inject(method = "renderLevel", at = @At("RETURN"))
    private void mccs$onRenderLevelEnd(DeltaTracker deltaTracker, boolean renderBlockOutline,
                                        Camera camera, GameRenderer gameRenderer,
                                        LightTexture lightTexture,
                                        Matrix4f frustumMatrix, Matrix4f projectionMatrix,
                                        CallbackInfo ci) {
        long elapsed = System.nanoTime() - mccs$renderStartNanos;
        mccs$totalRenderNanos.addAndGet(elapsed);
        long frame = mccs$frameCount.incrementAndGet();

        // Log every 30 seconds
        long now = System.nanoTime();
        if (now - mccs$lastLogTime > 30_000_000_000L) {
            mccs$lastLogTime = now;
            long totalNanos = mccs$totalRenderNanos.getAndSet(0);
            long frames = mccs$frameCount.getAndSet(0);

            if (frames > 0) {
                double avgMs = (totalNanos / (double) frames) / 1_000_000.0;
                long stateChanges = GlStateManager41.getAndResetStateChanges();
                long redundant = GlStateManager41.getAndResetRedundantChanges();

                ChunkRenderManager mgr = ChunkRenderManager.getInstance();
                mccs$logger.debug("Render stats: avgFrame={}ms, sections={}/{}, regions={}, " +
                                "glStateChanges={}, redundant={}",
                        String.format("%.2f", avgMs),
                        mgr.getVisibleSections(), mgr.getTotalSections(),
                        mgr.getTotalRegions(), stateChanges, redundant);
            }
        }
    }

    // ========== Sky render phase tracking ==========

    @Unique
    private static int mccs$skyLogCount = 0;

    /**
     * Signal SKY render phase start so ShaderBridge routes position_color → gbuffers_skybasic.
     *
     * MC 1.21.1: renderSky signature may have changed. Using a flexible match.
     */
    @Inject(method = "renderSky", at = @At("HEAD"))
    private void mccs$onRenderSkyStart(Matrix4f frustumMatrix, Matrix4f projectionMatrix,
                                        float partialTick, Camera camera,
                                        boolean isFoggy, Runnable setupFog,
                                        CallbackInfo ci) {
        ShaderBridge.getInstance().setRenderPhase(ShaderBridge.RenderPhase.SKY);
        if (mccs$skyLogCount < 3) {
            mccs$logger.info("[MCCS] renderSky START — phase set to SKY");
            mccs$skyLogCount++;
        }
    }

    /**
     * Clear SKY render phase after sky rendering completes.
     */
    @Inject(method = "renderSky", at = @At("RETURN"))
    private void mccs$onRenderSkyEnd(Matrix4f frustumMatrix, Matrix4f projectionMatrix,
                                      float partialTick, Camera camera,
                                      boolean isFoggy, Runnable setupFog,
                                      CallbackInfo ci) {
        ShaderBridge.getInstance().setRenderPhase(ShaderBridge.RenderPhase.NONE);
    }

    /**
     * Clear render manager when all chunks are invalidated (world change, etc.).
     */
    @Inject(method = "allChanged", at = @At("HEAD"))
    private void mccs$onAllChanged(CallbackInfo ci) {
        mccs$logger.debug("LevelRenderer.allChanged() - clearing render manager");
        ChunkRenderManager.getInstance().clear();
    }
}
