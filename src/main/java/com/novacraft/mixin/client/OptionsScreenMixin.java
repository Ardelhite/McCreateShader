package com.novacraft.mixin.client;

import com.novacraft.client.gui.VideoSettingsScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Replaces the vanilla "Video Settings..." button action in OptionsScreen
 * to open our VideoSettingsScreen instead.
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

        for (var child : this.children()) {
            if (child instanceof Button button) {
                Component videoText = Component.translatable("options.video");
                if (button.getMessage().getString().equals(videoText.getString())) {
                    replaceButtonAction(button, btn ->
                            Minecraft.getInstance().setScreen(new VideoSettingsScreen(self, options)));
                    break;
                }
            }
        }
    }

    private void replaceButtonAction(Button original, Button.OnPress newAction) {
        this.removeWidget(original);
        Button replacement = Button.builder(original.getMessage(), newAction)
                .bounds(original.getX(), original.getY(), original.getWidth(), original.getHeight())
                .build();
        this.addRenderableWidget(replacement);
    }
}
