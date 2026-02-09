package com.imperialarchitects.mccreateshader.gui;

import com.imperialarchitects.mccreateshader.config.MccsConfig;
import com.imperialarchitects.mccreateshader.core.GLCapabilities;
import com.imperialarchitects.mccreateshader.core.PlatformDetector;
import com.imperialarchitects.mccreateshader.shader.gui.ShaderPackSelectionScreen;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

/**
 * Main settings screen for McCreateShader.
 * Provides toggles for major feature modules and navigation to sub-screens.
 *
 * Layout:
 *   Title
 *   Platform info line
 *   [Toggle buttons for each feature category]
 *   [Sub-screen navigation: Shader Packs]
 *   [Done button]
 */
public class MccsSettingsScreen extends Screen {

    private final Screen parentScreen;
    private static final int BUTTON_WIDTH = 200;
    private static final int BUTTON_HEIGHT = 20;
    private static final int BUTTON_SPACING = 24;

    public MccsSettingsScreen(Screen parentScreen) {
        super(Component.literal("McCreateShader Settings"));
        this.parentScreen = parentScreen;
    }

    @Override
    protected void init() {
        int centerX = this.width / 2 - BUTTON_WIDTH / 2;
        int startY = 48;
        int row = 0;

        // Rendering Optimization toggle
        addRenderableWidget(createToggleButton(
                centerX, startY + BUTTON_SPACING * row++,
                "Chunk Rendering Optimization",
                MccsConfig.RENDERING.enableChunkOptimization,
                "Sodium-like optimized chunk batching and vertex format"
        ));

        // Shader Pipeline toggle
        addRenderableWidget(createToggleButton(
                centerX, startY + BUTTON_SPACING * row++,
                "Shader Pipeline",
                MccsConfig.SHADER.enableShaders,
                "Iris-like shader pack support"
        ));

        // Culling toggle (uses frustum culling as master toggle)
        addRenderableWidget(createToggleButton(
                centerX, startY + BUTTON_SPACING * row++,
                "Advanced Culling",
                MccsConfig.CULLING.enableFrustumCulling,
                "Frustum, occlusion, entity, and particle culling"
        ));

        // LOD toggle
        addRenderableWidget(createToggleButton(
                centerX, startY + BUTTON_SPACING * row++,
                "Level of Detail (LOD)",
                MccsConfig.LOD.enableLod,
                "Distant Horizons-like LOD rendering beyond render distance"
        ));

        // CTM toggle
        addRenderableWidget(createToggleButton(
                centerX, startY + BUTTON_SPACING * row++,
                "Connected Textures",
                MccsConfig.CTM.enableCtm,
                "OptiFine-compatible connected texture support"
        ));

        // Memory Optimization toggle
        addRenderableWidget(createToggleButton(
                centerX, startY + BUTTON_SPACING * row++,
                "Memory Optimization",
                MccsConfig.MEMORY.enableMemoryOptimization,
                "FerriteCore-like memory reduction for BlockStates and models"
        ));

        // Apple Silicon section (only show if on Apple Silicon)
        if (PlatformDetector.isAppleSilicon()) {
            addRenderableWidget(createToggleButton(
                    centerX, startY + BUTTON_SPACING * row++,
                    "Apple Silicon TBDR",
                    MccsConfig.APPLE_SILICON.enableTbdrOptimization,
                    "Tile-Based Deferred Rendering hints for Apple GPU"
            ));
        }

        row++; // spacer

        // Shader Packs sub-screen button
        addRenderableWidget(Button.builder(
                Component.literal("Shader Packs..."),
                button -> this.minecraft.setScreen(new ShaderPackSelectionScreen(this)))
                .bounds(centerX, startY + BUTTON_SPACING * row++, BUTTON_WIDTH, BUTTON_HEIGHT)
                .build());

        // Done button
        addRenderableWidget(Button.builder(
                CommonComponents.GUI_DONE,
                button -> onClose())
                .bounds(centerX, this.height - 28, BUTTON_WIDTH, BUTTON_HEIGHT)
                .build());
    }

    @Override
    public void render(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(guiGraphics);

        // Title
        guiGraphics.drawCenteredString(this.font, this.title, this.width / 2, 12, 0xFFFFFF);

        // Platform info
        String platformInfo = buildPlatformInfo();
        guiGraphics.drawCenteredString(this.font, platformInfo, this.width / 2, 28, 0x888888);

        super.render(guiGraphics, mouseX, mouseY, partialTick);
    }

    @Override
    public void onClose() {
        this.minecraft.setScreen(parentScreen);
    }

    /**
     * Create a toggle button that flips a boolean config value.
     */
    private Button createToggleButton(int x, int y, String label,
                                       net.minecraftforge.common.ForgeConfigSpec.BooleanValue configValue,
                                       String tooltipText) {
        boolean current = configValue.get();
        String stateText = current ? "\u00a7aON" : "\u00a7cOFF";
        Component buttonText = Component.literal(label + ": " + stateText);

        Button button = Button.builder(buttonText, btn -> {
            boolean newValue = !configValue.get();
            configValue.set(newValue);

            String newState = newValue ? "\u00a7aON" : "\u00a7cOFF";
            btn.setMessage(Component.literal(label + ": " + newState));
        }).bounds(x, y, BUTTON_WIDTH, BUTTON_HEIGHT).build();

        button.setTooltip(Tooltip.create(Component.literal(tooltipText)));

        return button;
    }

    /**
     * Build platform information string.
     */
    private String buildPlatformInfo() {
        StringBuilder sb = new StringBuilder();
        sb.append(PlatformDetector.getOS());

        if (PlatformDetector.isAppleSilicon()) {
            sb.append(" | Apple Silicon (P:").append(PlatformDetector.getPerformanceCores())
              .append(" E:").append(PlatformDetector.getEfficiencyCores()).append(")");
        }

        if (GLCapabilities.isDetected()) {
            sb.append(" | GL ").append(GLCapabilities.getMajorVersion())
              .append(".").append(GLCapabilities.getMinorVersion());
        }

        return sb.toString();
    }
}
