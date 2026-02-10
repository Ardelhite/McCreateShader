package com.imperialarchitects.mccreateshader.gui.screen;

import com.imperialarchitects.mccreateshader.gui.screen.VideoSettingsCategories.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.events.AbstractContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Scrollable right-side panel that displays setting groups and widgets
 * for the currently selected category. Supports search filtering.
 */
public class OptionPanel extends AbstractContainerEventHandler implements net.minecraft.client.gui.components.Renderable, NarratableEntry {

    private final int x;
    private final int y;
    private final int width;
    private final int height;

    private final List<AbstractWidget> widgets = new ArrayList<>();
    private final List<GuiEventListener> children = new ArrayList<>();
    private double scrollOffset = 0;
    private int contentHeight = 0;
    private String searchFilter = "";

    private Category currentCategory;

    private static final int PADDING = 4;
    private static final int WIDGET_SPACING = 2;

    public OptionPanel(int x, int y, int width, int height) {
        this.x = x;
        this.y = y;
        this.width = width;
        this.height = height;
    }

    public void setCategory(Category category) {
        this.currentCategory = category;
        rebuildWidgets();
    }

    public void setSearchFilter(String filter) {
        this.searchFilter = filter.toLowerCase(Locale.ROOT);
        rebuildWidgets();
    }

    private void rebuildWidgets() {
        widgets.clear();
        children.clear();
        scrollOffset = 0;

        if (currentCategory == null) return;

        int widgetWidth = width - PADDING * 2 - 8; // 8px for scrollbar area
        int currentY = 0;

        for (Group group : currentCategory.groups) {
            List<SettingAccessor<?>> filteredSettings = getFilteredSettings(group);
            if (filteredSettings.isEmpty()) continue;

            // Group header
            SettingWidgets.GroupHeaderWidget header = new SettingWidgets.GroupHeaderWidget(
                    x + PADDING, y + currentY, widgetWidth, group.getDisplayName());
            widgets.add(header);
            children.add(header);
            currentY += SettingWidgets.GROUP_HEADER_HEIGHT + WIDGET_SPACING;

            // Settings within group
            for (SettingAccessor<?> accessor : filteredSettings) {
                AbstractWidget widget = SettingWidgets.createWidget(
                        x + PADDING, y + currentY, widgetWidth, accessor);
                widgets.add(widget);
                children.add(widget);
                currentY += SettingWidgets.WIDGET_HEIGHT + WIDGET_SPACING;
            }

            currentY += 4; // Extra spacing between groups
        }

        contentHeight = currentY;
    }

    private List<SettingAccessor<?>> getFilteredSettings(Group group) {
        if (searchFilter.isEmpty()) return group.settings;

        List<SettingAccessor<?>> filtered = new ArrayList<>();
        for (SettingAccessor<?> setting : group.settings) {
            String key = setting.getSearchKey().toLowerCase(Locale.ROOT);
            String label = setting.getLabel().getString().toLowerCase(Locale.ROOT);
            if (key.contains(searchFilter) || label.contains(searchFilter)) {
                filtered.add(setting);
            }
        }
        return filtered;
    }

    @Override
    public void render(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        // Panel background
        guiGraphics.fill(x, y, x + width, y + height, 0xC0101010);

        // Scissor for scrollable area
        guiGraphics.enableScissor(x, y, x + width, y + height);

        int scrollY = (int) -scrollOffset;
        for (AbstractWidget widget : widgets) {
            // Temporarily adjust Y position for scroll
            int originalY = widget.getY();
            widget.setY(originalY + scrollY);

            // Only render visible widgets
            if (widget.getY() + widget.getHeight() >= y && widget.getY() < y + height) {
                widget.render(guiGraphics, mouseX, mouseY, partialTick);
            }

            widget.setY(originalY); // Restore
        }

        guiGraphics.disableScissor();

        // Scrollbar
        renderScrollbar(guiGraphics);
    }

    private void renderScrollbar(GuiGraphics guiGraphics) {
        if (contentHeight <= height) return;

        int scrollbarX = x + width - 6;
        int scrollbarWidth = 4;

        // Track
        guiGraphics.fill(scrollbarX, y, scrollbarX + scrollbarWidth, y + height, 0x40FFFFFF);

        // Thumb
        double ratio = (double) height / contentHeight;
        int thumbHeight = Math.max((int)(height * ratio), 16);
        int maxScroll = contentHeight - height;
        int thumbY = y + (maxScroll > 0 ? (int)((scrollOffset / maxScroll) * (height - thumbHeight)) : 0);

        guiGraphics.fill(scrollbarX, thumbY, scrollbarX + scrollbarWidth, thumbY + thumbHeight, 0xC0FFFFFF);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (isMouseOver(mouseX, mouseY)) {
            int maxScroll = Math.max(0, contentHeight - height);
            scrollOffset = Mth.clamp(scrollOffset - delta * 10, 0, maxScroll);
            return true;
        }
        return false;
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (!isMouseOver(mouseX, mouseY)) return false;

        // Adjust mouse Y for scroll offset
        double adjustedMouseY = mouseY + scrollOffset;
        for (AbstractWidget widget : widgets) {
            int wTop = widget.getY();
            int wBottom = wTop + widget.getHeight();
            if (mouseX >= widget.getX() && mouseX < widget.getX() + widget.getWidth()
                    && adjustedMouseY >= wTop && adjustedMouseY < wBottom) {
                // Temporarily set position for click handling
                int scrollY = (int) -scrollOffset;
                widget.setY(wTop + scrollY);
                boolean result = widget.mouseClicked(mouseX, mouseY, button);
                widget.setY(wTop);
                return result;
            }
        }
        return false;
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        for (AbstractWidget widget : widgets) {
            int scrollY = (int) -scrollOffset;
            int origY = widget.getY();
            widget.setY(origY + scrollY);
            if (widget.mouseDragged(mouseX, mouseY, button, dragX, dragY)) {
                widget.setY(origY);
                return true;
            }
            widget.setY(origY);
        }
        return false;
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        for (AbstractWidget widget : widgets) {
            int scrollY = (int) -scrollOffset;
            int origY = widget.getY();
            widget.setY(origY + scrollY);
            if (widget.mouseReleased(mouseX, mouseY, button)) {
                widget.setY(origY);
                return true;
            }
            widget.setY(origY);
        }
        return false;
    }

    public boolean isMouseOver(double mouseX, double mouseY) {
        return mouseX >= x && mouseX < x + width && mouseY >= y && mouseY < y + height;
    }

    @Override
    public List<? extends GuiEventListener> children() {
        return children;
    }

    @Override
    public NarrationPriority narrationPriority() {
        return NarrationPriority.NONE;
    }

    @Override
    public void updateNarration(NarrationElementOutput output) {
    }
}
