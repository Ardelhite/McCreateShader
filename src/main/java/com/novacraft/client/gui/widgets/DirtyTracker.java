package com.novacraft.client.gui.widgets;

import com.novacraft.client.gui.VideoSettingsCategories.Category;
import com.novacraft.client.gui.VideoSettingsCategories.Group;
import com.novacraft.client.gui.VideoSettingsCategories.SettingAccessor;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Tracks whether any setting has been modified since the screen was opened.
 * Used to enable/disable the Apply button.
 */
public class DirtyTracker {

    private final Map<SettingAccessor<?>, Object> snapshots = new LinkedHashMap<>();

    /**
     * Capture the current value of a single setting.
     */
    public <T> void snapshot(SettingAccessor<T> accessor) {
        snapshots.put(accessor, accessor.get());
    }

    /**
     * Capture all setting values across all categories.
     */
    public void snapshotAll(List<Category> categories) {
        snapshots.clear();
        for (Category cat : categories) {
            for (Group group : cat.groups) {
                for (SettingAccessor<?> accessor : group.settings) {
                    snapshot(accessor);
                }
            }
        }
    }

    /**
     * @return true if any setting's current value differs from the snapshot
     */
    @SuppressWarnings("unchecked")
    public boolean isDirty() {
        for (Map.Entry<SettingAccessor<?>, Object> entry : snapshots.entrySet()) {
            SettingAccessor<Object> acc = (SettingAccessor<Object>) entry.getKey();
            if (!Objects.equals(acc.get(), entry.getValue())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Re-capture all snapshots with current values (call after Apply).
     */
    @SuppressWarnings("unchecked")
    public void resnapshotAll() {
        for (Map.Entry<SettingAccessor<?>, Object> entry : snapshots.entrySet()) {
            SettingAccessor<Object> acc = (SettingAccessor<Object>) entry.getKey();
            entry.setValue(acc.get());
        }
    }
}
