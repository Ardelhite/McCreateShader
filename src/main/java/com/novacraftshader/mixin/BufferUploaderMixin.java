package com.novacraftshader.mixin;

import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.MeshData;
import com.novacraftshader.integration.ImmediateMirror;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Mirrors immediate-mode meshes -- entities, block entities -- into Vulkan.
 *
 * <p>{@code _drawWithShader} is the funnel every immediate mesh passes
 * through, on the render thread, at the exact moment the ambient GL state
 * (matrices, bound texture, shader colour) describes how it will be drawn.
 * The mirror copies what it wants; the game's own draw proceeds untouched on
 * the shadow context. Applied only in Vulkan-window mode.
 */
@Mixin(BufferUploader.class)
public abstract class BufferUploaderMixin {

    @Inject(method = "_drawWithShader", at = @At("HEAD"), cancellable = true)
    private static void novacraftshader$mirrorImmediate(MeshData meshData, CallbackInfo ci) {
        ImmediateMirror.capture(meshData);
        if (com.novacraftshader.graphics.RenderPath.suppressMirroredDraw()) {
            // The mesh was built for this draw and would leak unclosed.
            meshData.close();
            ci.cancel();
        }
    }
}
