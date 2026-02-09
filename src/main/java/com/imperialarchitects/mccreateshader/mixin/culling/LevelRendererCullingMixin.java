package com.imperialarchitects.mccreateshader.mixin.culling;

import com.imperialarchitects.mccreateshader.culling.CullingManager;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import com.mojang.blaze3d.vertex.PoseStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Captures camera state at the start of each frame for use by culling subsystems.
 */
@Mixin(LevelRenderer.class)
public class LevelRendererCullingMixin {

    @Inject(method = "renderLevel", at = @At("HEAD"))
    private void mccs$updateCullingCamera(PoseStack poseStack, float partialTick, long finishNanoTime,
                                          boolean renderBlockOutline, Camera camera,
                                          GameRenderer gameRenderer, LightTexture lightTexture,
                                          Matrix4f projectionMatrix, CallbackInfo ci) {
        Vec3 pos = camera.getPosition();
        CullingManager.getInstance().updateFrame(pos.x, pos.y, pos.z);
    }
}
