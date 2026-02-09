package com.imperialarchitects.mccreateshader.mixin.performance;

import com.imperialarchitects.mccreateshader.optimization.fps.DynamicFpsManager;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Hooks into the game loop to add Dynamic FPS limiting
 * when the window is unfocused or minimized.
 */
@Mixin(Minecraft.class)
public class MinecraftMixin {

    @Inject(method = "runTick", at = @At("HEAD"))
    private void mccs$onFrameStart(boolean renderLevel, CallbackInfo ci) {
        DynamicFpsManager.onFrameStart((Minecraft) (Object) this);
    }
}
