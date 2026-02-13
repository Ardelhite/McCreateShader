package com.novacraft.client.gui;

import com.novacraft.client.gui.VideoSettingsScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * Legacy settings screen that delegates to VideoSettingsScreen.
 * Kept for backward compatibility with any code that references this class.
 */
public class SettingsScreen extends Screen {

    private final Screen parentScreen;

    public SettingsScreen(Screen parentScreen) {
        super(Component.literal("NovaCraftMod Settings"));
        this.parentScreen = parentScreen;
    }

    @Override
    protected void init() {
        // Delegate to the new unified video settings screen
        this.minecraft.setScreen(new VideoSettingsScreen(parentScreen));
    }
}
