package com.imperialarchitects.mccreateshader.mixin.lod;

import com.imperialarchitects.mccreateshader.config.MccsConfig;
import com.imperialarchitects.mccreateshader.lod.LodChunkData;
import com.imperialarchitects.mccreateshader.lod.LodManager;
import com.imperialarchitects.mccreateshader.lod.LodRenderer;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Collection;

/**
 * Hooks into LevelRenderer to render LOD chunks after vanilla terrain.
 * LOD chunks are rendered beyond the vanilla render distance using
 * simplified geometry with average-color shading.
 */
@Mixin(value = LevelRenderer.class, priority = 1100)
public class LodLevelRendererMixin {

    @Unique
    private static final float[] mccs$mvpMatrix = new float[16];

    @Unique
    private static final float[] mccs$fogColor = new float[4];

    /**
     * Render LOD chunks after vanilla level rendering completes.
     */
    @Inject(method = "renderLevel", at = @At("RETURN"))
    private void mccs$renderLodChunks(PoseStack poseStack, float partialTick, long finishNanoTime,
                                       boolean renderBlockOutline, Camera camera,
                                       GameRenderer gameRenderer, LightTexture lightTexture,
                                       Matrix4f projectionMatrix, CallbackInfo ci) {
        if (!MccsConfig.LOD.enableLod.get()) return;

        LodManager manager = LodManager.getInstance();
        if (!manager.isInitialized()) return;

        LodRenderer renderer = manager.getRenderer();
        if (!renderer.isInitialized()) return;

        Minecraft mc = Minecraft.getInstance();
        int vanillaRenderDist = mc.options.renderDistance().get();
        int camChunkX = (int) Math.floor(camera.getPosition().x) >> 4;
        int camChunkZ = (int) Math.floor(camera.getPosition().z) >> 4;

        Collection<LodChunkData> visible = manager.getVisibleLodChunks(
                camChunkX, camChunkZ, vanillaRenderDist);

        if (visible.isEmpty()) return;

        // Build MVP matrix from PoseStack and projection
        Matrix4f modelView = poseStack.last().pose();
        Matrix4f mvp = new Matrix4f(projectionMatrix).mul(modelView);
        mvp.get(mccs$mvpMatrix);

        // Use Minecraft's current fog settings
        mccs$fogColor[0] = com.mojang.blaze3d.systems.RenderSystem.getShaderFogColor()[0];
        mccs$fogColor[1] = com.mojang.blaze3d.systems.RenderSystem.getShaderFogColor()[1];
        mccs$fogColor[2] = com.mojang.blaze3d.systems.RenderSystem.getShaderFogColor()[2];
        mccs$fogColor[3] = 1.0f;

        float fogStart = com.mojang.blaze3d.systems.RenderSystem.getShaderFogStart();
        float fogEnd = com.mojang.blaze3d.systems.RenderSystem.getShaderFogEnd();
        float camY = (float) camera.getPosition().y;

        renderer.render(visible, mccs$mvpMatrix, mccs$fogColor, fogStart, fogEnd, camY);
    }
}
