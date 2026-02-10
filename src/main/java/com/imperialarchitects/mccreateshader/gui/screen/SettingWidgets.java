package com.imperialarchitects.mccreateshader.gui.screen;

import com.imperialarchitects.mccreateshader.gui.screen.VideoSettingsCategories.*;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;

/**
 * Setting widget implementations for the video settings panel.
 * Provides Toggle, Slider (int/double), Enum cycle, and group header widgets.
 */
public final class SettingWidgets {

    private SettingWidgets() {}

    public static final int WIDGET_HEIGHT = 20;
    public static final int GROUP_HEADER_HEIGHT = 24;

    // ============================================================
    // Toggle Widget
    // ============================================================

    public static class ToggleWidget extends AbstractWidget {
        private final SettingAccessor<Boolean> accessor;

        public ToggleWidget(int x, int y, int width, SettingAccessor<Boolean> accessor) {
            super(x, y, width, WIDGET_HEIGHT, accessor.getLabel());
            this.accessor = accessor;
            setTooltip(Tooltip.create(accessor.getTooltip()));
            updateMessage();
        }

        @Override
        public void onClick(double mouseX, double mouseY) {
            accessor.set(!accessor.get());
            updateMessage();
        }

        private void updateMessage() {
            boolean val = accessor.get();
            Component label = accessor.getLabel();
            String state = val ? "\u00a7aON" : "\u00a7cOFF";
            setMessage(Component.literal("").append(label).append(": " + state));
        }

        @Override
        protected void renderWidget(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
            int bgColor = this.isHoveredOrFocused() ? 0xA0333333 : 0x80222222;
            guiGraphics.fill(getX(), getY(), getX() + getWidth(), getY() + getHeight(), bgColor);

            int textColor = this.active ? 0xFFFFFF : 0xA0A0A0;
            guiGraphics.drawCenteredString(
                    net.minecraft.client.Minecraft.getInstance().font,
                    getMessage(), getX() + getWidth() / 2, getY() + (getHeight() - 8) / 2, textColor);
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput output) {
            defaultButtonNarrationText(output);
        }
    }

    // ============================================================
    // Slider Widget (Int)
    // ============================================================

    public static class IntSliderWidget extends AbstractWidget {
        private final String labelKey;
        private final String suffix;
        private final int min;
        private final int max;
        private final SettingAccessor<Integer> accessor;
        private double sliderValue;
        private boolean dragging;

        public IntSliderWidget(int x, int y, int width, VanillaIntSliderAccessor accessor) {
            super(x, y, width, WIDGET_HEIGHT, accessor.getLabel());
            this.accessor = accessor;
            this.labelKey = null;
            this.min = accessor.getMin();
            this.max = accessor.getMax();
            this.suffix = accessor.getSuffix();
            this.sliderValue = toSliderValue(accessor.get());
            setTooltip(Tooltip.create(accessor.getTooltip()));
            updateMessage();
        }

        public IntSliderWidget(int x, int y, int width, ModIntSliderAccessor accessor) {
            super(x, y, width, WIDGET_HEIGHT, accessor.getLabel());
            this.accessor = accessor;
            this.labelKey = null;
            this.min = accessor.getMin();
            this.max = accessor.getMax();
            this.suffix = accessor.getSuffix();
            this.sliderValue = toSliderValue(accessor.get());
            setTooltip(Tooltip.create(accessor.getTooltip()));
            updateMessage();
        }

        private double toSliderValue(int val) {
            if (max == min) return 0.0;
            return (double)(val - min) / (double)(max - min);
        }

        private int fromSliderValue() {
            return min + (int)Math.round(sliderValue * (max - min));
        }

        @Override
        public void onClick(double mouseX, double mouseY) {
            setSliderFromMouse(mouseX);
            dragging = true;
        }

        @Override
        protected void onDrag(double mouseX, double mouseY, double dragX, double dragY) {
            setSliderFromMouse(mouseX);
        }

        @Override
        public void onRelease(double mouseX, double mouseY) {
            dragging = false;
        }

        private void setSliderFromMouse(double mouseX) {
            sliderValue = Mth.clamp((mouseX - (double)(getX() + 4)) / (double)(getWidth() - 8), 0.0, 1.0);
            accessor.set(fromSliderValue());
            updateMessage();
        }

        private void updateMessage() {
            int val = accessor.get();
            String valueStr = val + (suffix.isEmpty() ? "" : " " + suffix);
            setMessage(Component.literal("").append(accessor.getLabel()).append(": " + valueStr));
        }

        @Override
        protected void renderWidget(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
            int bgColor = this.isHoveredOrFocused() ? 0xA0333333 : 0x80222222;
            guiGraphics.fill(getX(), getY(), getX() + getWidth(), getY() + getHeight(), bgColor);

            // Slider track
            int trackY = getY() + getHeight() - 3;
            guiGraphics.fill(getX() + 4, trackY, getX() + getWidth() - 4, trackY + 2, 0xFF555555);

            // Slider thumb
            int thumbX = getX() + 4 + (int)(sliderValue * (getWidth() - 8));
            guiGraphics.fill(thumbX - 2, getY() + getHeight() - 5, thumbX + 2, getY() + getHeight() - 1, 0xFFCCCCCC);

            int textColor = this.active ? 0xFFFFFF : 0xA0A0A0;
            guiGraphics.drawCenteredString(
                    net.minecraft.client.Minecraft.getInstance().font,
                    getMessage(), getX() + getWidth() / 2, getY() + 2, textColor);
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput output) {
            defaultButtonNarrationText(output);
        }
    }

    // ============================================================
    // Slider Widget (Double)
    // ============================================================

    public static class DoubleSliderWidget extends AbstractWidget {
        private final String suffix;
        private final double min;
        private final double max;
        private final SettingAccessor<Double> accessor;
        private double sliderValue;
        private boolean dragging;

        public DoubleSliderWidget(int x, int y, int width, VanillaDoubleSliderAccessor accessor) {
            super(x, y, width, WIDGET_HEIGHT, accessor.getLabel());
            this.accessor = accessor;
            this.min = accessor.getMin();
            this.max = accessor.getMax();
            this.suffix = accessor.getSuffix();
            this.sliderValue = toSliderValue(accessor.get());
            setTooltip(Tooltip.create(accessor.getTooltip()));
            updateMessage();
        }

        public DoubleSliderWidget(int x, int y, int width, ModDoubleSliderAccessor accessor) {
            super(x, y, width, WIDGET_HEIGHT, accessor.getLabel());
            this.accessor = accessor;
            this.min = accessor.getMin();
            this.max = accessor.getMax();
            this.suffix = accessor.getSuffix();
            this.sliderValue = toSliderValue(accessor.get());
            setTooltip(Tooltip.create(accessor.getTooltip()));
            updateMessage();
        }

        private double toSliderValue(double val) {
            if (max == min) return 0.0;
            return (val - min) / (max - min);
        }

        private double fromSliderValue() {
            return min + sliderValue * (max - min);
        }

        @Override
        public void onClick(double mouseX, double mouseY) {
            setSliderFromMouse(mouseX);
            dragging = true;
        }

        @Override
        protected void onDrag(double mouseX, double mouseY, double dragX, double dragY) {
            setSliderFromMouse(mouseX);
        }

        @Override
        public void onRelease(double mouseX, double mouseY) {
            dragging = false;
        }

        private void setSliderFromMouse(double mouseX) {
            sliderValue = Mth.clamp((mouseX - (double)(getX() + 4)) / (double)(getWidth() - 8), 0.0, 1.0);
            double rounded = Math.round(fromSliderValue() * 100.0) / 100.0;
            accessor.set(rounded);
            updateMessage();
        }

        private void updateMessage() {
            double val = accessor.get();
            String valueStr = String.format("%.2f", val) + (suffix.isEmpty() ? "" : " " + suffix);
            setMessage(Component.literal("").append(accessor.getLabel()).append(": " + valueStr));
        }

        @Override
        protected void renderWidget(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
            int bgColor = this.isHoveredOrFocused() ? 0xA0333333 : 0x80222222;
            guiGraphics.fill(getX(), getY(), getX() + getWidth(), getY() + getHeight(), bgColor);

            // Slider track
            int trackY = getY() + getHeight() - 3;
            guiGraphics.fill(getX() + 4, trackY, getX() + getWidth() - 4, trackY + 2, 0xFF555555);

            // Slider thumb
            int thumbX = getX() + 4 + (int)(sliderValue * (getWidth() - 8));
            guiGraphics.fill(thumbX - 2, getY() + getHeight() - 5, thumbX + 2, getY() + getHeight() - 1, 0xFFCCCCCC);

            int textColor = this.active ? 0xFFFFFF : 0xA0A0A0;
            guiGraphics.drawCenteredString(
                    net.minecraft.client.Minecraft.getInstance().font,
                    getMessage(), getX() + getWidth() / 2, getY() + 2, textColor);
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput output) {
            defaultButtonNarrationText(output);
        }
    }

    // ============================================================
    // Enum Cycle Widget
    // ============================================================

    public static class EnumWidget<E> extends AbstractWidget {
        private final SettingAccessor<E> accessor;
        private final E[] values;

        @SuppressWarnings("unchecked")
        public EnumWidget(int x, int y, int width, VanillaEnumAccessor<E> accessor) {
            super(x, y, width, WIDGET_HEIGHT, accessor.getLabel());
            this.accessor = accessor;
            this.values = accessor.getValues();
            setTooltip(Tooltip.create(accessor.getTooltip()));
            updateMessage();
        }

        @SuppressWarnings("unchecked")
        public <T extends Enum<T>> EnumWidget(int x, int y, int width, ModEnumAccessor<T> accessor) {
            super(x, y, width, WIDGET_HEIGHT, accessor.getLabel());
            this.accessor = (SettingAccessor<E>) accessor;
            this.values = (E[]) accessor.getValues();
            setTooltip(Tooltip.create(accessor.getTooltip()));
            updateMessage();
        }

        @Override
        public void onClick(double mouseX, double mouseY) {
            E current = accessor.get();
            int idx = 0;
            for (int i = 0; i < values.length; i++) {
                if (values[i].equals(current)) {
                    idx = i;
                    break;
                }
            }
            idx = (idx + 1) % values.length;
            accessor.set(values[idx]);
            updateMessage();
        }

        private void updateMessage() {
            E val = accessor.get();
            setMessage(Component.literal("").append(accessor.getLabel()).append(": " + val.toString()));
        }

        @Override
        protected void renderWidget(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
            int bgColor = this.isHoveredOrFocused() ? 0xA0333333 : 0x80222222;
            guiGraphics.fill(getX(), getY(), getX() + getWidth(), getY() + getHeight(), bgColor);

            int textColor = this.active ? 0xFFFFFF : 0xA0A0A0;
            guiGraphics.drawCenteredString(
                    net.minecraft.client.Minecraft.getInstance().font,
                    getMessage(), getX() + getWidth() / 2, getY() + (getHeight() - 8) / 2, textColor);
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput output) {
            defaultButtonNarrationText(output);
        }
    }

    // ============================================================
    // Resolution Cycle Widget (String-based enum)
    // ============================================================

    public static class ResolutionWidget extends AbstractWidget {
        private final ResolutionAccessor accessor;
        private final String[] values;

        public ResolutionWidget(int x, int y, int width, ResolutionAccessor accessor) {
            super(x, y, width, WIDGET_HEIGHT, accessor.getLabel());
            this.accessor = accessor;
            this.values = accessor.getValues();
            setTooltip(Tooltip.create(accessor.getTooltip()));
            updateMessage();
        }

        @Override
        public void onClick(double mouseX, double mouseY) {
            String current = accessor.get();
            int idx = 0;
            for (int i = 0; i < values.length; i++) {
                if (values[i].equals(current)) {
                    idx = i;
                    break;
                }
            }
            idx = (idx + 1) % values.length;
            accessor.set(values[idx]);
            updateMessage();
        }

        private void updateMessage() {
            String val = accessor.get();
            setMessage(Component.literal("").append(accessor.getLabel()).append(": " + val));
        }

        @Override
        protected void renderWidget(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
            int bgColor = this.isHoveredOrFocused() ? 0xA0333333 : 0x80222222;
            guiGraphics.fill(getX(), getY(), getX() + getWidth(), getY() + getHeight(), bgColor);

            int textColor = this.active ? 0xFFFFFF : 0xA0A0A0;
            guiGraphics.drawCenteredString(
                    net.minecraft.client.Minecraft.getInstance().font,
                    getMessage(), getX() + getWidth() / 2, getY() + (getHeight() - 8) / 2, textColor);
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput output) {
            defaultButtonNarrationText(output);
        }
    }

    // ============================================================
    // Group Header (non-interactive)
    // ============================================================

    public static class GroupHeaderWidget extends AbstractWidget {
        public GroupHeaderWidget(int x, int y, int width, Component title) {
            super(x, y, width, GROUP_HEADER_HEIGHT, title);
            this.active = false;
        }

        @Override
        protected void renderWidget(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
            // Dark background for group header
            guiGraphics.fill(getX(), getY(), getX() + getWidth(), getY() + getHeight(), 0xC0181818);

            // Group title text
            guiGraphics.drawString(
                    net.minecraft.client.Minecraft.getInstance().font,
                    getMessage(), getX() + 6, getY() + (getHeight() - 8) / 2, 0xFFCC88);
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput output) {
            defaultButtonNarrationText(output);
        }

        @Override
        public void onClick(double mouseX, double mouseY) {
            // Non-interactive
        }
    }

    // ============================================================
    // Factory method: create widget from SettingAccessor
    // ============================================================

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static AbstractWidget createWidget(int x, int y, int width, SettingAccessor<?> accessor) {
        switch (accessor.getType()) {
            case TOGGLE:
                return new ToggleWidget(x, y, width, (SettingAccessor<Boolean>) accessor);
            case SLIDER_INT:
                if (accessor instanceof VanillaIntSliderAccessor) {
                    return new IntSliderWidget(x, y, width, (VanillaIntSliderAccessor) accessor);
                } else {
                    return new IntSliderWidget(x, y, width, (ModIntSliderAccessor) accessor);
                }
            case SLIDER_DOUBLE:
                if (accessor instanceof VanillaDoubleSliderAccessor) {
                    return new DoubleSliderWidget(x, y, width, (VanillaDoubleSliderAccessor) accessor);
                } else {
                    return new DoubleSliderWidget(x, y, width, (ModDoubleSliderAccessor) accessor);
                }
            case ENUM:
                if (accessor instanceof ResolutionAccessor) {
                    return new ResolutionWidget(x, y, width, (ResolutionAccessor) accessor);
                } else if (accessor instanceof VanillaEnumAccessor) {
                    return new EnumWidget(x, y, width, (VanillaEnumAccessor) accessor);
                } else {
                    return new EnumWidget(x, y, width, (ModEnumAccessor) accessor);
                }
            default:
                throw new IllegalArgumentException("Unknown setting type: " + accessor.getType());
        }
    }
}
