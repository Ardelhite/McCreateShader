package com.imperialarchitects.mccreateshader.mixin.culling;

import com.imperialarchitects.mccreateshader.culling.BlockEntityCuller;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Adds distance-based block entity culling.
 * Block entities beyond the culling distance are not rendered.
 */
@Mixin(BlockEntityRenderDispatcher.class)
public class BlockEntityRenderDispatcherMixin {

    @Shadow
    public Camera camera;

    @Inject(method = "render", at = @At("HEAD"), cancellable = true)
    private <E extends BlockEntity> void mccs$cullBlockEntity(E blockEntity, float partialTick,
                                                               PoseStack poseStack, MultiBufferSource bufferSource,
                                                               CallbackInfo ci) {
        if (!BlockEntityCuller.shouldRender(blockEntity, this.camera)) {
            ci.cancel();
        }
    }
}
