package com.imperialarchitects.mccreateshader.gui;

import com.imperialarchitects.mccreateshader.gui.screen.MccsVideoSettingsScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * Legacy settings screen that delegates to MccsVideoSettingsScreen.
 * Kept for backward compatibility with any code that references this class.
 */
public class MccsSettingsScreen extends Screen {

    private final Screen parentScreen;

    public MccsSettingsScreen(Screen parentScreen) {
        super(Component.literal("McCreateShader Settings"));
        this.parentScreen = parentScreen;
    }

    @Override
    protected void init() {
        // Delegate to the new unified video settings screen
        this.minecraft.setScreen(new MccsVideoSettingsScreen(parentScreen));
    }
}
