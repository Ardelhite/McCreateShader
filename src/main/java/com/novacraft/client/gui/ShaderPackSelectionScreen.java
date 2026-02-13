package com.novacraft.client.gui;

import com.novacraft.forge.ForgeConfigBridge;
import com.novacraft.client.shader.pack.ShaderPackManager;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * GUI screen for selecting and managing shader packs.
 * Accessible from the video settings or a keybind.
 *
 * Features:
 * - Lists all detected shader packs from shaderpacks/ directory
 * - Shows currently active pack
 * - Apply/Reload/Off buttons
 * - Shader pack info display
 */
public class ShaderPackSelectionScreen extends Screen {

    private final Screen parentScreen;
    private ShaderPackList packList;
    private Button applyButton;
    private Button reloadButton;
    private String selectedPackName = "";

    public ShaderPackSelectionScreen(Screen parentScreen) {
        super(Component.literal("Shader Packs"));
        this.parentScreen = parentScreen;
    }

    @Override
    protected void init() {
        ShaderPackManager manager = ShaderPackManager.getInstance();
        manager.scanShaderPacks();

        selectedPackName = manager.getActivePackName();

        // Pack list
        packList = new ShaderPackList(manager.getAvailablePacks());
        addWidget(packList);

        // Buttons - two rows
        int buttonRow2Y = this.height - 28;
        int buttonRow1Y = buttonRow2Y - 24;
        int buttonWidth = 80;
        int centerX = this.width / 2;

        // Row 1: Apply, Reload, Off
        applyButton = addRenderableWidget(Button.builder(
                Component.literal("Apply"), button -> applyShaderPack())
                .bounds(centerX - buttonWidth - 42, buttonRow1Y, buttonWidth, 20)
                .build());

        reloadButton = addRenderableWidget(Button.builder(
                Component.literal("Reload"), button -> reloadShaderPack())
                .bounds(centerX - buttonWidth / 2, buttonRow1Y, buttonWidth, 20)
                .build());

        addRenderableWidget(Button.builder(
                Component.literal("Off"), button -> disableShaders())
                .bounds(centerX + buttonWidth / 2 + 2, buttonRow1Y, buttonWidth, 20)
                .build());

        // Row 2: Open Folder, Done
        int wideButtonWidth = 150;
        addRenderableWidget(Button.builder(
                Component.translatable("mccs.shader.openFolder"), button -> openShaderPackFolder())
                .bounds(centerX - wideButtonWidth - 2, buttonRow2Y, wideButtonWidth, 20)
                .build());

        addRenderableWidget(Button.builder(
                CommonComponents.GUI_DONE, button -> onClose())
                .bounds(centerX + 2, buttonRow2Y, wideButtonWidth, 20)
                .build());

        updateButtonStates();
    }

    @Override
    public void render(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(guiGraphics);
        packList.render(guiGraphics, mouseX, mouseY, partialTick);

        guiGraphics.drawCenteredString(this.font, this.title, this.width / 2, 8, 0xFFFFFF);

        // Show active pack info
        ShaderPackManager manager = ShaderPackManager.getInstance();
        String activeInfo = manager.isShadersActive()
                ? "Active: " + manager.getActivePackName()
                : "Shaders: Off";
        guiGraphics.drawCenteredString(this.font, activeInfo, this.width / 2, 20, 0xAAAAAA);

        super.render(guiGraphics, mouseX, mouseY, partialTick);
    }

    @Override
    public void onClose() {
        this.minecraft.setScreen(parentScreen);
    }

    private void applyShaderPack() {
        if (selectedPackName.isEmpty()) return;
        ShaderPackManager manager = ShaderPackManager.getInstance();

        // No-op if same pack is already active
        if (selectedPackName.equals(manager.getActivePackName())) {
            this.minecraft.setScreen(parentScreen);
            return;
        }

        // Show loading screen — it renders one frame of "Loading shaders..."
        // then triggers the heavy shader compilation on the second frame.
        this.minecraft.setScreen(new ShaderLoadingScreen(parentScreen, selectedPackName, false));
    }

    private void reloadShaderPack() {
        this.minecraft.setScreen(new ShaderLoadingScreen(parentScreen, null, true));
    }

    private void disableShaders() {
        ShaderPackManager.getInstance().requestUnloadShaderPack();
        // Clear config
        ForgeConfigBridge.SHADER.shaderPackName.set("");
        if (ForgeConfigBridge.CLIENT_SPEC.isLoaded()) {
            ForgeConfigBridge.CLIENT_SPEC.save();
        }
        selectedPackName = "";
        updateButtonStates();
    }

    private void openShaderPackFolder() {
        Path shaderpacksDir = Minecraft.getInstance().gameDirectory.toPath().resolve("shaderpacks");
        try {
            Files.createDirectories(shaderpacksDir);
        } catch (IOException ignored) {
        }
        Util.getPlatform().openFile(shaderpacksDir.toFile());
    }

    private void updateButtonStates() {
        applyButton.active = !selectedPackName.isEmpty();
        reloadButton.active = ShaderPackManager.getInstance().isShadersActive();
    }

    /**
     * Selection list widget for shader packs.
     */
    private class ShaderPackList extends ObjectSelectionList<ShaderPackList.Entry> {

        public ShaderPackList(List<String> packs) {
            super(ShaderPackSelectionScreen.this.minecraft,
                    ShaderPackSelectionScreen.this.width,
                    ShaderPackSelectionScreen.this.height - 64,
                    32,
                    ShaderPackSelectionScreen.this.height - 58,
                    18);

            for (String pack : packs) {
                addEntry(new Entry(pack));
            }
        }

        @Override
        protected int getScrollbarPosition() {
            return this.width - 6;
        }

        @Override
        public int getRowWidth() {
            return this.width - 20;
        }

        private class Entry extends ObjectSelectionList.Entry<Entry> {
            private final String packName;

            Entry(String packName) {
                this.packName = packName;
            }

            @Override
            public Component getNarration() {
                return Component.literal(packName);
            }

            @Override
            public void render(GuiGraphics guiGraphics, int index, int top, int left,
                               int width, int height, int mouseX, int mouseY,
                               boolean isMouseOver, float partialTick) {
                boolean isActive = packName.equals(ShaderPackManager.getInstance().getActivePackName());
                boolean isSelected = packName.equals(selectedPackName);

                int color = isActive ? 0x55FF55 : (isSelected ? 0xFFFF55 : 0xFFFFFF);
                String prefix = isActive ? "[Active] " : "";

                guiGraphics.drawString(
                        ShaderPackSelectionScreen.this.font,
                        prefix + packName,
                        left + 2, top + 2, color);
            }

            @Override
            public boolean mouseClicked(double mouseX, double mouseY, int button) {
                selectedPackName = packName;
                ShaderPackList.this.setSelected(this);
                updateButtonStates();
                return true;
            }
        }
    }
}
