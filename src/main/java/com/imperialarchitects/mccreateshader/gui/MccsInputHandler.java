package com.imperialarchitects.mccreateshader.gui;

import com.imperialarchitects.mccreateshader.McCreateShader;
import com.imperialarchitects.mccreateshader.gui.screen.MccsVideoSettingsScreen;
import com.imperialarchitects.mccreateshader.shader.gui.ShaderPackSelectionScreen;
import net.minecraft.client.Minecraft;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.InputEvent;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * Handles keybinding registration and input processing for McCreateShader.
 *
 * Key bindings:
 *   F8 — Open McCreateShader settings screen
 *   (unbound) — Toggle debug overlay
 *   (unbound) — Open shader pack selection
 */
@Mod.EventBusSubscriber(modid = McCreateShader.MOD_ID, value = Dist.CLIENT)
public class MccsInputHandler {

    /**
     * Process key presses each tick.
     */
    @SubscribeEvent
    public static void onKeyInput(InputEvent.Key event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen != null) return; // Don't process when GUI is open

        if (MccsKeyBindings.OPEN_SETTINGS.consumeClick()) {
            mc.setScreen(new MccsVideoSettingsScreen(null));
        }

        if (MccsKeyBindings.TOGGLE_DEBUG.consumeClick()) {
            MccsDebugOverlay.toggle();
        }

        if (MccsKeyBindings.OPEN_SHADERS.consumeClick()) {
            mc.setScreen(new ShaderPackSelectionScreen(null));
        }
    }

    /**
     * Register key bindings. Called on MOD event bus.
     * Separate class needed because RegisterKeyMappingsEvent is on MOD bus.
     */
    @Mod.EventBusSubscriber(modid = McCreateShader.MOD_ID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.MOD)
    public static class ModBusHandler {
        @SubscribeEvent
        public static void onRegisterKeyMappings(RegisterKeyMappingsEvent event) {
            event.register(MccsKeyBindings.OPEN_SETTINGS);
            event.register(MccsKeyBindings.TOGGLE_DEBUG);
            event.register(MccsKeyBindings.OPEN_SHADERS);
        }
    }
}
