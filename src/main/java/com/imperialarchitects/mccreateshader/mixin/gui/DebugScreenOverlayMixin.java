package com.imperialarchitects.mccreateshader.mixin.gui;

import com.imperialarchitects.mccreateshader.gui.MccsDebugOverlay;
import net.minecraft.client.gui.components.DebugScreenOverlay;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;

/**
 * Hooks into the F3 debug screen to append McCreateShader performance stats.
 * Added to the left panel (game information) after vanilla entries.
 */
@Mixin(DebugScreenOverlay.class)
public class DebugScreenOverlayMixin {

    /**
     * Append McCreateShader debug info to the game information panel.
     */
    @Inject(method = "getGameInformation", at = @At("RETURN"))
    private void mccs$appendDebugInfo(CallbackInfoReturnable<List<String>> cir) {
        if (!MccsDebugOverlay.isEnabled()) return;

        List<String> lines = cir.getReturnValue();
        lines.addAll(MccsDebugOverlay.getDebugLines());
    }
}
