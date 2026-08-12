package com.novacraftshader.mixin;

import com.mojang.blaze3d.platform.GlStateManager;
import com.novacraftshader.integration.TextureUpdateMirror;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Sees every incremental texture upload -- sprite animation frames above all
 * -- at the moment the bytes exist on the CPU. The mirror principle applied
 * to texture updates: copying here is how the backends keep a 256 MB modpack
 * atlas current without ever reading it back (unified plan §7 lesson 23).
 */
@Mixin(GlStateManager.class)
public abstract class GlStateManagerMixin {

    @Inject(method = "_texSubImage2D", at = @At("HEAD"), remap = false)
    private static void novacraftshader$mirrorTexSubImage(int target, int level,
            int xOffset, int yOffset, int width, int height, int format,
            int type, long pixels, CallbackInfo ci) {
        TextureUpdateMirror.capture(target, level, xOffset, yOffset,
                width, height, format, type, pixels);
    }
}
