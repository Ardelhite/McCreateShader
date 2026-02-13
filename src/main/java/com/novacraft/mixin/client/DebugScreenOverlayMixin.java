package com.novacraft.mixin.client;

import com.novacraft.client.gui.DebugOverlay;
import net.minecraft.client.gui.components.DebugScreenOverlay;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;

/**
 * Hooks into the F3 debug screen to append NovaCraftMod performance stats.
 * Added to the left panel (game information) after vanilla entries.
 */
@Mixin(DebugScreenOverlay.class)
public class DebugScreenOverlayMixin {

    /**
     * Append NovaCraftMod debug info to the game information panel.
     */
    @Inject(method = "getGameInformation", at = @At("RETURN"))
    private void mccs$appendDebugInfo(CallbackInfoReturnable<List<String>> cir) {
        if (!DebugOverlay.isEnabled()) return;

        List<String> lines = cir.getReturnValue();
        lines.addAll(DebugOverlay.getDebugLines());
    }
}
