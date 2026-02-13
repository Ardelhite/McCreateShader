package com.novacraft.client.gui;

import com.novacraft.forge.ForgeConfigBridge;
import com.novacraft.client.gui.VideoSettingsCategories.Category;
import com.novacraft.client.gui.ShaderPackSelectionScreen;
import com.novacraft.client.gui.widgets.DirtyTracker;
import com.novacraft.client.gui.widgets.CategoryList;
import com.novacraft.client.gui.widgets.OptionPanel;
import com.mojang.blaze3d.platform.Window;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.List;

/**
 * Embeddium/Sodium-style unified video settings screen.
 * Replaces the vanilla VideoSettingsScreen with a sidebar + detail panel layout.
 */
public class VideoSettingsScreen extends Screen {

    private final Screen parentScreen;
    private final Options options;
    private List<Category> categories;

    private EditBox searchBox;
    private CategoryList categoryList;
    private OptionPanel optionPanel;
    private Button applyButton;
    private DirtyTracker dirtyTracker;

    private static final int SIDEBAR_WIDTH = 120;
    private static final int TOP_BAR_HEIGHT = 28;
    private static final int BOTTOM_BAR_HEIGHT = 32;
    private static final int MARGIN = 4;

    public VideoSettingsScreen(Screen parentScreen, Options options) {
        super(Component.translatable("mccs.screen.videoSettings"));
        this.parentScreen = parentScreen;
        this.options = options;
    }

    /** Constructor for F8 key (no vanilla Options needed). */
    public VideoSettingsScreen(Screen parentScreen) {
        this(parentScreen, Minecraft.getInstance().options);
    }

    @Override
    protected void init() {
        categories = VideoSettingsCategories.buildCategories();
        dirtyTracker = new DirtyTracker();
        dirtyTracker.snapshotAll(categories);

        int contentTop = TOP_BAR_HEIGHT + MARGIN;
        int contentBottom = this.height - BOTTOM_BAR_HEIGHT;
        int contentHeight = contentBottom - contentTop;
        int panelLeft = MARGIN + SIDEBAR_WIDTH + MARGIN;
        int panelWidth = this.width - panelLeft - MARGIN;

        // ---- Top bar ----
        searchBox = new EditBox(this.font, MARGIN, MARGIN, this.width / 2 - MARGIN * 2, 20,
                Component.translatable("mccs.search.placeholder"));
        searchBox.setHint(Component.translatable("mccs.search.placeholder"));
        searchBox.setResponder(this::onSearchChanged);
        searchBox.setMaxLength(128);
        addRenderableWidget(searchBox);

        // Shader Packs button (right side of top bar)
        int shaderBtnWidth = 120;
        addRenderableWidget(Button.builder(
                Component.translatable("mccs.button.shaderPacks"),
                button -> this.minecraft.setScreen(new ShaderPackSelectionScreen(this)))
                .bounds(this.width - shaderBtnWidth - MARGIN, MARGIN, shaderBtnWidth, 20)
                .build());

        // ---- Sidebar ----
        categoryList = new CategoryList(
                this.minecraft, SIDEBAR_WIDTH, contentHeight,
                contentTop, 20,
                categories, this::onCategorySelected);
        categoryList.setX(MARGIN);
        addWidget(categoryList);

        // ---- Option panel ----
        optionPanel = new OptionPanel(panelLeft, contentTop, panelWidth, contentHeight);
        addWidget(optionPanel);

        // Select first category to populate the panel
        if (!categories.isEmpty()) {
            optionPanel.setCategory(categories.get(0));
        }

        // ---- Bottom bar ----
        int buttonWidth = 80;
        int buttonY = this.height - BOTTOM_BAR_HEIGHT + 4;

        applyButton = Button.builder(
                Component.translatable("mccs.button.apply"),
                button -> applySettings())
                .bounds(this.width - buttonWidth * 2 - MARGIN * 2, buttonY, buttonWidth, 20)
                .build();
        applyButton.active = false;
        addRenderableWidget(applyButton);

        addRenderableWidget(Button.builder(
                Component.translatable("mccs.button.done"),
                button -> onClose())
                .bounds(this.width - buttonWidth - MARGIN, buttonY, buttonWidth, 20)
                .build());
    }

    private void onCategorySelected(Category category) {
        if (optionPanel != null) {
            optionPanel.setCategory(category);
            optionPanel.setSearchFilter(searchBox != null ? searchBox.getValue() : "");
        }
    }

    private void onSearchChanged(String query) {
        if (optionPanel != null) {
            optionPanel.setSearchFilter(query);
        }
    }

    private void applySettings() {
        Minecraft mc = Minecraft.getInstance();
        this.options.save();

        if (ForgeConfigBridge.CLIENT_SPEC.isLoaded()) {
            ForgeConfigBridge.CLIENT_SPEC.save();
        }
        if (ForgeConfigBridge.COMMON_SPEC.isLoaded()) {
            ForgeConfigBridge.COMMON_SPEC.save();
        }

        Window window = mc.getWindow();
        window.changeFullscreenVideoMode();
        window.updateVsync(this.options.enableVsync().get());
        mc.resizeDisplay();

        if (mc.levelRenderer != null) {
            mc.levelRenderer.allChanged();
        }

        if (dirtyTracker != null) {
            dirtyTracker.resnapshotAll();
        }
    }

    @Override
    public void render(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(guiGraphics, mouseX, mouseY, partialTick);

        if (applyButton != null && dirtyTracker != null) {
            applyButton.active = dirtyTracker.isDirty();
        }

        categoryList.render(guiGraphics, mouseX, mouseY, partialTick);
        optionPanel.render(guiGraphics, mouseX, mouseY, partialTick);
        super.render(guiGraphics, mouseX, mouseY, partialTick);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (optionPanel.isMouseOver(mouseX, mouseY)) {
            return optionPanel.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
        }
        if (categoryList.isMouseOver(mouseX, mouseY)) {
            return categoryList.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (optionPanel.isMouseOver(mouseX, mouseY)) {
            return optionPanel.mouseClicked(mouseX, mouseY, button);
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (optionPanel.mouseDragged(mouseX, mouseY, button, dragX, dragY)) {
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (optionPanel.mouseReleased(mouseX, mouseY, button)) {
            return true;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public void onClose() {
        applySettings();
        this.minecraft.setScreen(parentScreen);
    }
}
