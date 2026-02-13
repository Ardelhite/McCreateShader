package com.novacraft.client.gui;

import com.novacraft.forge.NovaCraftMod;
import com.novacraft.client.gui.VideoSettingsScreen;
import com.novacraft.client.gui.ShaderPackSelectionScreen;
import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;

/**
 * Handles keybinding registration and input processing for NovaCraftMod.
 */
@EventBusSubscriber(modid = NovaCraftMod.MOD_ID, value = Dist.CLIENT)
public class InputHandler {

    @SubscribeEvent
    public static void onKeyInput(InputEvent.Key event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen != null) return;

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

    @EventBusSubscriber(modid = NovaCraftMod.MOD_ID, value = Dist.CLIENT, bus = EventBusSubscriber.Bus.MOD)
    public static class ModBusHandler {
        @SubscribeEvent
        public static void onRegisterKeyMappings(RegisterKeyMappingsEvent event) {
            event.register(KeyBindings.OPEN_SETTINGS);
            event.register(KeyBindings.TOGGLE_DEBUG);
            event.register(KeyBindings.OPEN_SHADERS);
        }
    }
}
