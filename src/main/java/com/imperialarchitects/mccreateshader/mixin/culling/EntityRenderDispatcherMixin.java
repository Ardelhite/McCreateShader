package com.imperialarchitects.mccreateshader.mixin.culling;

import com.imperialarchitects.mccreateshader.culling.EntityCuller;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Adds configurable distance-based entity culling on top of vanilla's frustum culling.
 */
@Mixin(EntityRenderDispatcher.class)
public class EntityRenderDispatcherMixin {

    @Inject(method = "shouldRender", at = @At("HEAD"), cancellable = true)
    private <E extends Entity> void mccs$cullEntity(E entity, Frustum frustum,
                                                     double camX, double camY, double camZ,
                                                     CallbackInfoReturnable<Boolean> cir) {
        if (!EntityCuller.shouldRender(entity, camX, camY, camZ)) {
            cir.setReturnValue(false);
        }
    }
}
