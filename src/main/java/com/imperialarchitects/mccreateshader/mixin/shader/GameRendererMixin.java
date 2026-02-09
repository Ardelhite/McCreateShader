package com.imperialarchitects.mccreateshader.mixin.shader;

import com.imperialarchitects.mccreateshader.shader.ShaderPackManager;
import com.imperialarchitects.mccreateshader.shader.pipeline.ShaderPipeline;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.logging.LogUtils;
import net.minecraft.client.renderer.GameRenderer;
import org.slf4j.Logger;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Hooks into GameRenderer to integrate the shader pipeline.
 * - Begins/ends shader frames around level rendering
 * - Executes shadow pass before scene rendering
 * - Executes composite/final passes after scene rendering
 * - Handles shader reload on resource reload
 */
@Mixin(GameRenderer.class)
public class GameRendererMixin {

    @Unique
    private static final Logger mccs$logger = LogUtils.getLogger();

    /**
     * Before rendering the level: begin shader frame and execute shadow pass.
     */
    @Inject(method = "renderLevel", at = @At("HEAD"))
    private void mccs$onRenderLevelStart(float partialTick, long nanoTime,
                                          PoseStack poseStack, CallbackInfo ci) {
        ShaderPackManager manager = ShaderPackManager.getInstance();
        if (!manager.isShadersActive()) return;

        ShaderPipeline pipeline = manager.getActivePipeline();
        pipeline.beginFrame();

        // Shadow pass
        pipeline.beginShadowPass();
        pipeline.endShadowPass();

        // Begin gbuffers phase (scene FBO)
        pipeline.beginGbuffersPhase();
    }

    /**
     * After rendering the level: execute deferred, composite, and final passes.
     */
    @Inject(method = "renderLevel", at = @At("RETURN"))
    private void mccs$onRenderLevelEnd(float partialTick, long nanoTime,
                                        PoseStack poseStack, CallbackInfo ci) {
        ShaderPackManager manager = ShaderPackManager.getInstance();
        if (!manager.isShadersActive()) return;

        ShaderPipeline pipeline = manager.getActivePipeline();

        // End gbuffers phase
        pipeline.endGbuffersPhase();

        float width = manager.getFramebufferManager().getSceneWidth();
        float height = manager.getFramebufferManager().getSceneHeight();

        // Deferred passes
        pipeline.executeDeferredPasses(width, height);

        // Composite passes
        pipeline.executeCompositePasses(width, height);

        // Final pass (output to screen)
        pipeline.executeFinalPass(width, height);

        pipeline.endFrame();
    }

    /**
     * Handle window resize to update framebuffers.
     */
    @Inject(method = "resize", at = @At("TAIL"))
    private void mccs$onResize(int width, int height, CallbackInfo ci) {
        ShaderPackManager.getInstance().onResize(width, height);
    }
}
