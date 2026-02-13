package com.novacraft.client.gui.widgets;

import com.novacraft.client.gui.VideoSettingsCategories.Category;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.network.chat.Component;

import java.util.List;
import java.util.function.Consumer;

/**
 * Sidebar category list for the video settings screen.
 * Displays category names with selection highlighting.
 */
public class CategoryList extends ObjectSelectionList<CategoryList.Entry> {

    private final Consumer<Category> onCategorySelected;

    public CategoryList(Minecraft minecraft, int width, int height, int top, int itemHeight,
                        List<Category> categories, Consumer<Category> onCategorySelected) {
        super(minecraft, width, height, top, itemHeight);
        this.onCategorySelected = onCategorySelected;

        for (Category cat : categories) {
            addEntry(new Entry(cat));
        }

        // Select first category by default
        if (!children().isEmpty()) {
            setSelected(children().get(0));
        }
    }

    @Override
    public void setSelected(Entry entry) {
        super.setSelected(entry);
        if (entry != null) {
            onCategorySelected.accept(entry.category);
        }
    }

    @Override
    protected int getScrollbarPosition() {
        return this.getX() + this.getWidth() - 4;
    }

    @Override
    public int getRowWidth() {
        return this.getWidth() - 8;
    }

    @Override
    public boolean isMouseOver(double mouseX, double mouseY) {
        return mouseY >= (double)this.getY() && mouseY <= (double)this.getBottom()
                && mouseX >= (double)this.getX() && mouseX <= (double)this.getRight();
    }

    @Override
    protected void renderListBackground(GuiGraphics guiGraphics) {
        guiGraphics.fill(this.getX(), this.getY(), this.getRight(), this.getBottom(), 0xC0181818);
    }

    public class Entry extends ObjectSelectionList.Entry<Entry> {
        final Category category;

        public Entry(Category category) {
            this.category = category;
        }

        @Override
        public Component getNarration() {
            return category.getDisplayName();
        }

        @Override
        public void render(GuiGraphics guiGraphics, int index, int top, int left,
                           int width, int height, int mouseX, int mouseY,
                           boolean isMouseOver, float partialTick) {
            boolean selected = CategoryList.this.getSelected() == this;

            // Selection/hover background
            if (selected) {
                guiGraphics.fill(left - 2, top - 1, left + width + 2, top + height + 1, 0x80446688);
            } else if (isMouseOver) {
                guiGraphics.fill(left - 2, top - 1, left + width + 2, top + height + 1, 0x40446688);
            }

            int textColor = selected ? 0xFFFFFF : (isMouseOver ? 0xDDDDDD : 0xAAAAAA);
            guiGraphics.drawString(
                    CategoryList.this.minecraft.font,
                    category.getDisplayName(),
                    left + 4, top + (height - 8) / 2, textColor);
        }

        @Override
        public boolean mouseClicked(double mouseX, double mouseY, int button) {
            CategoryList.this.setSelected(this);
            return true;
        }
    }
}
