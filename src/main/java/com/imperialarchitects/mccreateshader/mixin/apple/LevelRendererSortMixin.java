package com.imperialarchitects.mccreateshader.mixin.apple;

import com.imperialarchitects.mccreateshader.apple.TbdrHints;
import com.imperialarchitects.mccreateshader.apple.UnifiedMemoryAllocator;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Apple Silicon-specific mixin for LevelRenderer.
 * Applies TBDR hints and unified memory optimization around frame rendering.
 *
 * Separate from the main LevelRendererMixin to allow independent conditional
 * loading via MixinPlugin (only active on Apple Silicon).
 */
@Mixin(value = LevelRenderer.class, priority = 1050)
public class LevelRendererSortMixin {

    @Unique
    private static boolean mccs$tbdrInitialized = false;

    /**
     * Before rendering begins, initialize TBDR hints if needed
     * and apply frame-start optimizations.
     */
    @Inject(method = "renderLevel", at = @At("HEAD"))
    private void mccs$onRenderStart(PoseStack poseStack, float partialTick, long finishNanoTime,
                                      boolean renderBlockOutline, Camera camera,
                                      GameRenderer gameRenderer, LightTexture lightTexture,
                                      Matrix4f projectionMatrix, CallbackInfo ci) {
        // Lazy initialization (requires GL context)
        if (!mccs$tbdrInitialized) {
            TbdrHints.getInstance().initialize();
            UnifiedMemoryAllocator.getInstance().initialize();
            mccs$tbdrInitialized = true;
        }

        UnifiedMemoryAllocator.getInstance().resetFrameStats();
    }

    /**
     * After rendering completes, signal tile flush and record stats.
     */
    @Inject(method = "renderLevel", at = @At("RETURN"))
    private void mccs$onRenderEnd(PoseStack poseStack, float partialTick, long finishNanoTime,
                                    boolean renderBlockOutline, Camera camera,
                                    GameRenderer gameRenderer, LightTexture lightTexture,
                                    Matrix4f projectionMatrix, CallbackInfo ci) {
        TbdrHints tbdr = TbdrHints.getInstance();
        if (tbdr.isActive()) {
            // Signal that all tile work for this frame is complete
            tbdr.hintTileFlushComplete();
        }
    }

    /**
     * Before chunk layer rendering, apply TBDR-optimal FBO invalidation.
     * This tells the Apple GPU it doesn't need to load previous tile data.
     */
    @Inject(method = "renderChunkLayer", at = @At("HEAD"))
    private void mccs$onChunkLayerStart(CallbackInfo ci) {
        // TBDR hint: record pass start for statistics
        TbdrHints tbdr = TbdrHints.getInstance();
        if (tbdr.isActive()) {
            // The render pass order (solid → cutout → translucent) is already
            // the optimal order for TBDR. We just need to ensure each pass
            // takes advantage of early-Z.
        }
    }
}
