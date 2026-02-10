package com.imperialarchitects.mccreateshader.mixin.gui;

import com.imperialarchitects.mccreateshader.gui.screen.MccsVideoSettingsScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.OptionsScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Replaces the vanilla "Video Settings..." button action in OptionsScreen
 * to open MccsVideoSettingsScreen instead of VideoSettingsScreen.
 *
 * Strategy: After init(), iterate over all children and find the button
 * that navigates to VideoSettingsScreen, then replace its onPress callback.
 */
@Mixin(OptionsScreen.class)
public abstract class OptionsScreenMixin extends Screen {

    protected OptionsScreenMixin(Component title) {
        super(title);
    }

    @Inject(method = "init", at = @At("RETURN"))
    private void mccs$replaceVideoSettingsButton(CallbackInfo ci) {
        OptionsScreen self = (OptionsScreen)(Object)this;
        Options options = Minecraft.getInstance().options;

        // The vanilla "Video Settings..." button has the translation key "options.video"
        // We find it by message text and replace the onPress handler
        for (var child : this.children()) {
            if (child instanceof Button button) {
                String msg = button.getMessage().getString();
                // Check for both English and translated "Video Settings..." text
                // Vanilla uses Component.translatable("options.video")
                Component videoText = Component.translatable("options.video");
                if (button.getMessage().getString().equals(videoText.getString())) {
                    // Replace the button's onPress to open our screen
                    replaceButtonAction(button, btn ->
                            Minecraft.getInstance().setScreen(new MccsVideoSettingsScreen(self, options)));
                    break;
                }
            }
        }
    }

    /**
     * Replace a button's onPress via a new wrapper button at the same position.
     * Since Button.onPress is private final, we replace the widget entirely.
     */
    private void replaceButtonAction(Button original, Button.OnPress newAction) {
        // Remove the original
        this.removeWidget(original);

        // Create replacement at same position with same message
        Button replacement = Button.builder(original.getMessage(), newAction)
                .bounds(original.getX(), original.getY(), original.getWidth(), original.getHeight())
                .build();

        this.addRenderableWidget(replacement);
    }
}
