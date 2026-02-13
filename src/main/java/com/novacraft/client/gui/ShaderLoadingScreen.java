package com.novacraft.client.gui;

import com.novacraft.client.shader.pack.ShaderPackManager;
import com.mojang.logging.LogUtils;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;

/**
 * A loading screen that ensures the "Loading shaders..." message is
 * actually rendered to the user before triggering the heavy shader
 * compilation work.
 *
 * Calling loadShaderPack() directly during screen.render() corrupts
 * GL state (FBO bindings, shader programs) because it happens mid-frame.
 * Instead, this screen:
 *   1. Renders the loading message for at least one frame
 *   2. On tick(): Queues the load via requestLoadShaderPack() and
 *      closes the screen (returning to the game world)
 *   3. Next renderLevel: processPendingActions() at HEAD executes
 *      the load at the correct point in the frame lifecycle, before
 *      any FBO manipulation.
 */
public class ShaderLoadingScreen extends Screen {

    private static final Logger LOGGER = LogUtils.getLogger();

    private final String packName;
    private final boolean isReload;
    private boolean hasRendered = false;
    private boolean loadQueued = false;

    public ShaderLoadingScreen(Screen parentScreen, String packName, boolean isReload) {
        super(Component.literal(isReload ? "Reloading shaders..." : "Loading shaders..."));
        this.packName = packName;
        this.isReload = isReload;
    }

    @Override
    public void render(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(guiGraphics, mouseX, mouseY, partialTick);
        guiGraphics.drawCenteredString(this.font, this.title, this.width / 2, this.height / 2 - 10, 0xFFFFFF);
        super.render(guiGraphics, mouseX, mouseY, partialTick);
        hasRendered = true;
    }

    @Override
    public void tick() {
        // Wait until at least one frame has been rendered (loading text visible),
        // then queue the shader load and close the screen.
        // Using tick() instead of render() for screen transitions is safer
        // because tick() runs outside the rendering pipeline.
        if (hasRendered && !loadQueued) {
            loadQueued = true;
            LOGGER.info("[MCCS] ShaderLoadingScreen: queueing shader load and closing screen");
            ShaderPackManager manager = ShaderPackManager.getInstance();
            if (isReload) {
                manager.requestReloadShaderPack();
            } else {
                manager.requestLoadShaderPack(packName);
            }
            // Close screen entirely — return to game world.
            // setScreen(null) with an active level closes the screen overlay.
            this.minecraft.setScreen(null);
        }
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return false;
    }
}
