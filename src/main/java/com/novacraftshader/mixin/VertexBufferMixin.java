package com.novacraftshader.mixin;

import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.novacraftshader.integration.TerrainMirror;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Mirrors terrain meshes into Vulkan as they are uploaded to GL.
 *
 * <p>{@code VertexBuffer.upload} is the single funnel through which every
 * compiled chunk section reaches the GPU, already on the render thread and
 * with the mesh bytes still in hand -- the one moment the same bytes can be
 * copied into a Vulkan buffer with no extra synchronization. The mirror
 * filters for the BLOCK format, so the many other vertex buffers (fonts,
 * clouds, sky discs) pass through untouched.
 *
 * <p>{@code close} is the matching end of the lifetime: the mirror parks its
 * copy until in-flight frames drain. Applied only in Vulkan-window mode; see
 * the mixin config plugin.
 */
@Mixin(VertexBuffer.class)
public abstract class VertexBufferMixin {

    @Inject(method = "upload(Lcom/mojang/blaze3d/vertex/MeshData;)V", at = @At("HEAD"))
    private void novacraftshader$mirrorUpload(MeshData meshData, CallbackInfo ci) {
        TerrainMirror.captureMesh((VertexBuffer) (Object) this, meshData);
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void novacraftshader$mirrorClose(CallbackInfo ci) {
        TerrainMirror.evict((VertexBuffer) (Object) this);
    }
}
