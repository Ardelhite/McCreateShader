package com.imperialarchitects.mccreateshader.mixin.culling;

import com.imperialarchitects.mccreateshader.culling.ParticleCuller;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Camera;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Redirects particle rendering to add distance-based culling.
 * Particles beyond the culling distance are skipped entirely.
 */
@Mixin(ParticleEngine.class)
public class ParticleEngineMixin {

    @Redirect(
            method = "render(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource$BufferSource;Lnet/minecraft/client/renderer/LightTexture;Lnet/minecraft/client/Camera;FLnet/minecraft/client/renderer/culling/Frustum;)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/particle/Particle;render(Lcom/mojang/blaze3d/vertex/VertexConsumer;Lnet/minecraft/client/Camera;F)V"
            ),
            remap = false
    )
    private void mccs$cullParticle(Particle particle, VertexConsumer buffer, Camera camera, float partialTick) {
        ParticleAccessor accessor = (ParticleAccessor) particle;
        if (ParticleCuller.shouldRender(accessor.mccs$getX(), accessor.mccs$getY(), accessor.mccs$getZ(), camera)) {
            particle.render(buffer, camera, partialTick);
        }
    }
}
