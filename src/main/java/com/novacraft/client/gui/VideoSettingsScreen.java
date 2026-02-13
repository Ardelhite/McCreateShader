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
 *
 * Layout:
 *   Top:    [Search box]                          [Shader Packs...]
 *   Left:   Category sidebar
 *   Right:  Scrollable settings detail panel
 *   Bottom: [Apply] [Done]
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
        int panelLeft = MARGIN + SIDEBAR_WIDTH + MARGIN;
        int panelWidth = this.width - panelLeft - MARGIN;

        // ---- Top bar ----

        // Search box (left side of top bar)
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
                this.minecraft, SIDEBAR_WIDTH, contentBottom - contentTop,
                contentTop, contentBottom, 20,
                categories, this::onCategorySelected);
        categoryList.setLeftPos(MARGIN);
        addWidget(categoryList);

        // ---- Option panel ----
        optionPanel = new OptionPanel(panelLeft, contentTop, panelWidth, contentBottom - contentTop);
        addWidget(optionPanel);

        // Select first category to populate the panel
        if (!categories.isEmpty()) {
            optionPanel.setCategory(categories.get(0));
        }

        // ---- Bottom bar ----
        int buttonWidth = 80;
        int buttonY = this.height - BOTTOM_BAR_HEIGHT + 4;

        // Apply button (disabled until a setting changes)
        applyButton = Button.builder(
                Component.translatable("mccs.button.apply"),
                button -> applySettings())
                .bounds(this.width - buttonWidth * 2 - MARGIN * 2, buttonY, buttonWidth, 20)
                .build();
        applyButton.active = false;
        addRenderableWidget(applyButton);

        // Done button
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

        // Save vanilla options
        this.options.save();

        // Save Forge mod configs
        if (ForgeConfigBridge.CLIENT_SPEC.isLoaded()) {
            ForgeConfigBridge.CLIENT_SPEC.save();
        }
        if (ForgeConfigBridge.COMMON_SPEC.isLoaded()) {
            ForgeConfigBridge.COMMON_SPEC.save();
        }

        // Apply resolution / fullscreen changes
        Window window = mc.getWindow();
        window.changeFullscreenVideoMode();

        // Apply VSync
        window.updateVsync(this.options.enableVsync().get());

        // Resize display (applies GUI scale, resolution overrides)
        mc.resizeDisplay();

        // Trigger chunk reload if render distance etc. changed
        if (mc.levelRenderer != null) {
            mc.levelRenderer.allChanged();
        }

        // Re-snapshot so Apply becomes disabled again
        if (dirtyTracker != null) {
            dirtyTracker.resnapshotAll();
        }
    }

    @Override
    public void render(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(guiGraphics);

        // Update Apply button state based on dirty tracking
        if (applyButton != null && dirtyTracker != null) {
            applyButton.active = dirtyTracker.isDirty();
        }

        // Render sidebar
        categoryList.render(guiGraphics, mouseX, mouseY, partialTick);

        // Render option panel
        optionPanel.render(guiGraphics, mouseX, mouseY, partialTick);

        // Render top bar widgets + bottom bar widgets (via super)
        super.render(guiGraphics, mouseX, mouseY, partialTick);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (optionPanel.isMouseOver(mouseX, mouseY)) {
            return optionPanel.mouseScrolled(mouseX, mouseY, delta);
        }
        if (categoryList.isMouseOver(mouseX, mouseY)) {
            return categoryList.mouseScrolled(mouseX, mouseY, delta);
        }
        return super.mouseScrolled(mouseX, mouseY, delta);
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

