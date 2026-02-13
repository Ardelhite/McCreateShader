package com.novacraft.mixin.client;

import com.novacraft.client.render.pipeline.DynamicFpsManager;
import com.novacraft.client.shader.pack.ShaderPackManager;
import com.novacraft.client.shader.pipeline.ShaderBridge;
import com.novacraft.client.shader.pipeline.ShaderPipeline;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ReceivingLevelScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import org.slf4j.Logger;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Hooks into the game loop for Dynamic FPS limiting and shader cleanup.
 */
@Mixin(Minecraft.class)
public class MinecraftMixin {

    @Unique
    private static final Logger mccs$LOGGER = LogUtils.getLogger();

    @Inject(method = "runTick", at = @At("HEAD"))
    private void mccs$onFrameStart(boolean renderLevel, CallbackInfo ci) {
        DynamicFpsManager.onFrameStart((Minecraft) (Object) this);
    }

    /**
     * When leaving a world (level == null), clear the main render target and
     * reset shader pipeline state to prevent stale shader output from
     * persisting on the title screen.
     */
    @Inject(method = "setLevel", at = @At("HEAD"))
    private void mccs$onSetLevel(ClientLevel level, ReceivingLevelScreen.Reason reason, CallbackInfo ci) {
        if (level == null) {
            mccs$LOGGER.info("[MCCS] setLevel(null): clearing mainRenderTarget and resetting pipeline state");

            // Clear mainRenderTarget to black (prevent stale shader output on title screen)
            Minecraft mc = (Minecraft) (Object) this;
            mc.getMainRenderTarget().clear(false);
            mc.getMainRenderTarget().bindWrite(false);

            // Reset pipeline frame state without unloading the shader pack
            ShaderPackManager mgr = ShaderPackManager.getInstance();
            if (mgr.isShadersActive()) {
                mgr.getActivePipeline().resetFrameState();
            }
            ShaderBridge.getInstance().resetLogCounter();
        }
    }
}
