package com.novacraftshader.mixin;

import com.novacraftshader.integration.SodiumTerrainMirror;
import net.caffeinemc.mods.sodium.client.gl.device.CommandList;
import net.caffeinemc.mods.sodium.client.gl.device.MultiDrawBatch;
import net.caffeinemc.mods.sodium.client.gl.tessellation.GlTessellation;
import net.caffeinemc.mods.sodium.client.render.chunk.ChunkRenderMatrices;
import net.caffeinemc.mods.sodium.client.render.chunk.DefaultChunkRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.lists.ChunkRenderListIterable;
import net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegion;
import net.caffeinemc.mods.sodium.client.render.chunk.shader.ChunkShaderInterface;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import net.caffeinemc.mods.sodium.client.render.viewport.CameraTransform;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Mirrors Sodium's terrain draw submission.
 *
 * <p>Three taps on {@code DefaultChunkRenderer}, matching its own per-frame
 * shape: the pass begins with the matrices ({@code render}), each region
 * announces its camera-relative offset and geometry buffer just before its
 * batch ({@code setModelMatrixUniforms} -- the offset math here is the same
 * {@code origin - int - frac} Sodium feeds its uniform), and the finished
 * multi-draw batch is read out as it executes. Everything is reduced to
 * primitives at this boundary; see {@link SodiumTerrainMirror}.
 *
 * <p>Compiled against the pinned Sodium and applied only when the running
 * Sodium is the anchored 0.7/0.8 line; see the mixin config plugin.
 */
@Mixin(value = DefaultChunkRenderer.class, remap = false)
public abstract class SodiumChunkRendererMixin {

    @Inject(method = "render", at = @At("HEAD"), remap = false)
    private void novacraftshader$beginPass(ChunkRenderMatrices matrices,
                                           CommandList commandList,
                                           ChunkRenderListIterable renderLists,
                                           TerrainRenderPass renderPass,
                                           CameraTransform camera,
                                           boolean useBlockFaceCulling,
                                           CallbackInfo ci) {
        SodiumTerrainMirror.beginPass(
                new Matrix4f(matrices.modelView()),
                new Matrix4f(matrices.projection()),
                renderPass.isTranslucent(),
                com.mojang.blaze3d.systems.RenderSystem.getShaderFogColor(),
                com.mojang.blaze3d.systems.RenderSystem.getShaderFogStart(),
                com.mojang.blaze3d.systems.RenderSystem.getShaderFogEnd(),
                com.mojang.blaze3d.systems.RenderSystem.getShaderFogShape().getIndex());
    }

    @Inject(method = "setModelMatrixUniforms", at = @At("HEAD"), remap = false)
    private static void novacraftshader$captureRegion(ChunkShaderInterface shader,
                                                      RenderRegion region,
                                                      CameraTransform camera,
                                                      CallbackInfo ci) {
        RenderRegion.DeviceResources resources = region.getResources();
        if (resources == null) {
            return;
        }
        var indexBuffer = resources.getIndexBuffer();
        SodiumTerrainMirror.setRegion(
                resources.getGeometryBuffer().handle(),
                indexBuffer == null ? 0 : indexBuffer.handle(),
                (region.getOriginX() - camera.intX) - camera.fracX,
                (region.getOriginY() - camera.intY) - camera.fracY,
                (region.getOriginZ() - camera.intZ) - camera.fracZ);
    }

    @Inject(method = "executeDrawBatch", at = @At("HEAD"), remap = false,
            cancellable = true)
    private static void novacraftshader$captureBatch(CommandList commandList,
                                                     GlTessellation tessellation,
                                                     MultiDrawBatch batch,
                                                     CallbackInfo ci) {
        SodiumTerrainMirror.captureBatch(batch.size,
                batch.pElementCount, batch.pElementPointer, batch.pBaseVertex);
        if (com.novacraftshader.graphics.RenderPath.suppressMirroredDraw()) {
            ci.cancel();
        }
    }
}
