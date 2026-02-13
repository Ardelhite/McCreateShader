package com.novacraft.client.gui;

import com.novacraft.forge.NovaCraftMod;
import com.novacraft.client.gui.VideoSettingsScreen;
import com.novacraft.client.gui.ShaderPackSelectionScreen;
import net.minecraft.client.Minecraft;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.InputEvent;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * Handles keybinding registration and input processing for NovaCraftMod.
 *
 * Key bindings:
 *   F8 — Open NovaCraftMod settings screen
 *   (unbound) — Toggle debug overlay
 *   (unbound) — Open shader pack selection
 */
@Mod.EventBusSubscriber(modid = NovaCraftMod.MOD_ID, value = Dist.CLIENT)
public class InputHandler {

    /**
     * Process key presses each tick.
     */
    @SubscribeEvent
    public static void onKeyInput(InputEvent.Key event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen != null) return; // Don't process when GUI is open

        if (KeyBindings.OPEN_SETTINGS.consumeClick()) {
            mc.setScreen(new VideoSettingsScreen(null));
        }

        if (KeyBindings.TOGGLE_DEBUG.consumeClick()) {
            DebugOverlay.toggle();
        }

        if (KeyBindings.OPEN_SHADERS.consumeClick()) {
            mc.setScreen(new ShaderPackSelectionScreen(null));
        }
    }

    /**
     * Register key bindings. Called on MOD event bus.
     * Separate class needed because RegisterKeyMappingsEvent is on MOD bus.
     */
    @Mod.EventBusSubscriber(modid = NovaCraftMod.MOD_ID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.MOD)
    public static class ModBusHandler {
        @SubscribeEvent
        public static void onRegisterKeyMappings(RegisterKeyMappingsEvent event) {
            event.register(KeyBindings.OPEN_SETTINGS);
            event.register(KeyBindings.TOGGLE_DEBUG);
            event.register(KeyBindings.OPEN_SHADERS);
        }
    }
}
