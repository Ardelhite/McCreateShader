package com.novacraft.mixin.client;

import com.novacraft.client.shader.pipeline.ShaderBridge;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Intercepts terrain chunk rendering to replace MC's shader programs
 * with our gbuffers programs.
 *
 * MC 1.20.1 terrain rendering flow in renderChunkLayer():
 *   1. renderType.setupRenderState()     - sets the shader via RenderSystem
 *   2. shader = RenderSystem.getShader()  - gets the active shader
 *   3. shader.apply()                     - binds MC's program + uploads uniforms
 *   4. FOR EACH visible chunk section:
 *        set CHUNK_OFFSET uniform
 *        vertexBuffer.bind()
 *        vertexBuffer.draw()              - bare glDrawElements
 *   5. shader.clear()
 *   6. renderType.clearRenderState()
 *
 * Unlike entities (which use drawWithShader()), terrain calls draw() directly.
 * We inject at apply() to set up terrain state, and at clear() to clean up.
 * The per-chunk program swap happens in VertexBufferMixin.draw().
 */
@Mixin(LevelRenderer.class)
public class LevelRendererTerrainMixin {

    /**
     * After MC's shader is applied in renderChunkLayer, prepare terrain interception.
     * At this point: MC's program is bound and global uniforms are uploaded.
     * We briefly bind our gbuffers program to set frame-constant uniforms
     * (samplers, shadow textures, frame data), then restore MC's program
     * so MC's per-chunk CHUNK_OFFSET uploads target MC's program correctly.
     */
    @Inject(method = "renderChunkLayer",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/ShaderInstance;apply()V",
                    shift = At.Shift.AFTER))
    private void mccs$afterApplyInChunkLayer(RenderType renderType, PoseStack poseStack,
                                              double camX, double camY, double camZ,
                                              Matrix4f projection, CallbackInfo ci) {
        ShaderInstance shader = RenderSystem.getShader();
        if (shader == null) return;

        ShaderBridge.getInstance().setTerrainActive(
                shader.getName(), poseStack.last().pose(), projection);
    }

    /**
     * Before MC clears its shader, clean up terrain interception state.
     * Restores MRT drawBuffers for subsequent rendering.
     */
    @Inject(method = "renderChunkLayer",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/ShaderInstance;clear()V"))
    private void mccs$beforeClearInChunkLayer(RenderType renderType, PoseStack poseStack,
                                               double camX, double camY, double camZ,
                                               Matrix4f projection, CallbackInfo ci) {
        ShaderBridge.getInstance().clearTerrainActive();
    }
}
