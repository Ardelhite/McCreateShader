package com.novacraft.client.gui;

import com.novacraft.core.config.ConfigValue;
import com.novacraft.core.config.LodConfig;
import com.novacraft.forge.ForgeConfigBridge;
import com.novacraft.core.util.PlatformDetector;
import com.mojang.blaze3d.platform.Monitor;
import com.mojang.blaze3d.platform.VideoMode;
import com.mojang.blaze3d.platform.Window;
import net.minecraft.client.Minecraft;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.Options;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Defines all video settings categories, groups, and individual settings.
 * Provides a unified SettingAccessor interface to wrap both vanilla OptionInstance
 * and Forge config values.
 */
public final class VideoSettingsCategories {

    private VideoSettingsCategories() {}

    // ============================================================
    // SettingAccessor — unified interface for all setting types
    // ============================================================

    public enum SettingType { TOGGLE, SLIDER_INT, SLIDER_DOUBLE, ENUM }

    public interface SettingAccessor<T> {
        T get();
        void set(T value);
        Component getLabel();
        Component getTooltip();
        SettingType getType();
        String getSearchKey();
    }

    // ============================================================
    // Data structures
    // ============================================================

    public static class Category {
        public final String translationKey;
        public final List<Group> groups;

        public Category(String translationKey, List<Group> groups) {
            this.translationKey = translationKey;
            this.groups = Collections.unmodifiableList(groups);
        }

        public Component getDisplayName() {
            return Component.translatable(translationKey);
        }
    }

    public static class Group {
        public final String translationKey;
        public final List<SettingAccessor<?>> settings;

        public Group(String translationKey, List<SettingAccessor<?>> settings) {
            this.translationKey = translationKey;
            this.settings = Collections.unmodifiableList(settings);
        }

        public Component getDisplayName() {
            return Component.translatable(translationKey);
        }
    }

    // ============================================================
    // Accessor implementations
    // ============================================================

    /** Wraps a vanilla OptionInstance as a SettingAccessor for toggles. */
    public static class VanillaToggleAccessor implements SettingAccessor<Boolean> {
        private final Supplier<OptionInstance<Boolean>> optionSupplier;
        private final String labelKey;
        private final String tooltipKey;

        public VanillaToggleAccessor(Supplier<OptionInstance<Boolean>> optionSupplier, String labelKey, String tooltipKey) {
            this.optionSupplier = optionSupplier;
            this.labelKey = labelKey;
            this.tooltipKey = tooltipKey;
        }

        @Override public Boolean get() { return optionSupplier.get().get(); }
        @Override public void set(Boolean value) { optionSupplier.get().set(value); }
        @Override public Component getLabel() { return Component.translatable(labelKey); }
        @Override public Component getTooltip() { return Component.translatable(tooltipKey); }
        @Override public SettingType getType() { return SettingType.TOGGLE; }
        @Override public String getSearchKey() { return labelKey; }
    }

    /** Wraps a vanilla OptionInstance with integer values (slider). */
    public static class VanillaIntSliderAccessor implements SettingAccessor<Integer> {
        private final Supplier<OptionInstance<Integer>> optionSupplier;
        private final String labelKey;
        private final String tooltipKey;
        private final int min;
        private final int max;
        private final String suffix;

        public VanillaIntSliderAccessor(Supplier<OptionInstance<Integer>> optionSupplier, String labelKey, String tooltipKey, int min, int max, String suffix) {
            this.optionSupplier = optionSupplier;
            this.labelKey = labelKey;
            this.tooltipKey = tooltipKey;
            this.min = min;
            this.max = max;
            this.suffix = suffix;
        }

        @Override public Integer get() { return optionSupplier.get().get(); }
        @Override public void set(Integer value) { optionSupplier.get().set(value); }
        @Override public Component getLabel() { return Component.translatable(labelKey); }
        @Override public Component getTooltip() { return Component.translatable(tooltipKey); }
        @Override public SettingType getType() { return SettingType.SLIDER_INT; }
        @Override public String getSearchKey() { return labelKey; }
        public int getMin() { return min; }
        public int getMax() { return max; }
        public String getSuffix() { return suffix; }
    }

    /** Wraps a vanilla OptionInstance with double values (slider). */
    public static class VanillaDoubleSliderAccessor implements SettingAccessor<Double> {
        private final Supplier<OptionInstance<Double>> optionSupplier;
        private final String labelKey;
        private final String tooltipKey;
        private final double min;
        private final double max;
        private final String suffix;

        public VanillaDoubleSliderAccessor(Supplier<OptionInstance<Double>> optionSupplier, String labelKey, String tooltipKey, double min, double max, String suffix) {
            this.optionSupplier = optionSupplier;
            this.labelKey = labelKey;
            this.tooltipKey = tooltipKey;
            this.min = min;
            this.max = max;
            this.suffix = suffix;
        }

        @Override public Double get() { return optionSupplier.get().get(); }
        @Override public void set(Double value) { optionSupplier.get().set(value); }
        @Override public Component getLabel() { return Component.translatable(labelKey); }
        @Override public Component getTooltip() { return Component.translatable(tooltipKey); }
        @Override public SettingType getType() { return SettingType.SLIDER_DOUBLE; }
        @Override public String getSearchKey() { return labelKey; }
        public double getMin() { return min; }
        public double getMax() { return max; }
        public String getSuffix() { return suffix; }
    }

    /** Wraps a vanilla enum-style OptionInstance (cycles through values). */
    @SuppressWarnings("unchecked")
    public static class VanillaEnumAccessor<E> implements SettingAccessor<E> {
        private final Supplier<OptionInstance<E>> optionSupplier;
        private final String labelKey;
        private final String tooltipKey;
        private final E[] values;

        public VanillaEnumAccessor(Supplier<OptionInstance<E>> optionSupplier, String labelKey, String tooltipKey, E[] values) {
            this.optionSupplier = optionSupplier;
            this.labelKey = labelKey;
            this.tooltipKey = tooltipKey;
            this.values = values;
        }

        @Override public E get() { return optionSupplier.get().get(); }
        @Override public void set(E value) { optionSupplier.get().set(value); }
        @Override public Component getLabel() { return Component.translatable(labelKey); }
        @Override public Component getTooltip() { return Component.translatable(tooltipKey); }
        @Override public SettingType getType() { return SettingType.ENUM; }
        @Override public String getSearchKey() { return labelKey; }
        public E[] getValues() { return values; }
    }

    /** Wraps a mod ConfigValue<Boolean> as a toggle. */
    public static class ModToggleAccessor implements SettingAccessor<Boolean> {
        private final ConfigValue<Boolean> config;
        private final String labelKey;
        private final String tooltipKey;

        public ModToggleAccessor(ConfigValue<Boolean> config, String labelKey, String tooltipKey) {
            this.config = config;
            this.labelKey = labelKey;
            this.tooltipKey = tooltipKey;
        }

        @Override public Boolean get() { return config.get(); }
        @Override public void set(Boolean value) { config.set(value); }
        @Override public Component getLabel() { return Component.translatable(labelKey); }
        @Override public Component getTooltip() { return Component.translatable(tooltipKey); }
        @Override public SettingType getType() { return SettingType.TOGGLE; }
        @Override public String getSearchKey() { return labelKey; }
    }

    /** Wraps a mod ConfigValue<Integer> as an int slider. */
    public static class ModIntSliderAccessor implements SettingAccessor<Integer> {
        private final ConfigValue<Integer> config;
        private final String labelKey;
        private final String tooltipKey;
        private final int min;
        private final int max;
        private final String suffix;

        public ModIntSliderAccessor(ConfigValue<Integer> config, String labelKey, String tooltipKey, int min, int max, String suffix) {
            this.config = config;
            this.labelKey = labelKey;
            this.tooltipKey = tooltipKey;
            this.min = min;
            this.max = max;
            this.suffix = suffix;
        }

        @Override public Integer get() { return config.get(); }
        @Override public void set(Integer value) { config.set(value); }
        @Override public Component getLabel() { return Component.translatable(labelKey); }
        @Override public Component getTooltip() { return Component.translatable(tooltipKey); }
        @Override public SettingType getType() { return SettingType.SLIDER_INT; }
        @Override public String getSearchKey() { return labelKey; }
        public int getMin() { return min; }
        public int getMax() { return max; }
        public String getSuffix() { return suffix; }
    }

    /** Wraps a mod ConfigValue<Double> as a double slider. */
    public static class ModDoubleSliderAccessor implements SettingAccessor<Double> {
        private final ConfigValue<Double> config;
        private final String labelKey;
        private final String tooltipKey;
        private final double min;
        private final double max;
        private final String suffix;

        public ModDoubleSliderAccessor(ConfigValue<Double> config, String labelKey, String tooltipKey, double min, double max, String suffix) {
            this.config = config;
            this.labelKey = labelKey;
            this.tooltipKey = tooltipKey;
            this.min = min;
            this.max = max;
            this.suffix = suffix;
        }

        @Override public Double get() { return config.get(); }
        @Override public void set(Double value) { config.set(value); }
        @Override public Component getLabel() { return Component.translatable(labelKey); }
        @Override public Component getTooltip() { return Component.translatable(tooltipKey); }
        @Override public SettingType getType() { return SettingType.SLIDER_DOUBLE; }
        @Override public String getSearchKey() { return labelKey; }
        public double getMin() { return min; }
        public double getMax() { return max; }
        public String getSuffix() { return suffix; }
    }

    /** Custom accessor for fullscreen resolution modes. */
    public static class ResolutionAccessor implements SettingAccessor<String> {
        private final String labelKey;
        private final String tooltipKey;
        private String[] modes;

        public ResolutionAccessor(String labelKey, String tooltipKey) {
            this.labelKey = labelKey;
            this.tooltipKey = tooltipKey;
        }

        private String[] getModes() {
            if (modes == null) {
                Window window = Minecraft.getInstance().getWindow();
                Monitor monitor = window.findBestMonitor();
                List<String> modeList = new ArrayList<>();
                modeList.add("auto");
                if (monitor != null) {
                    for (int i = monitor.getModeCount() - 1; i >= 0; i--) {
                        VideoMode mode = monitor.getMode(i);
                        String desc = mode.getWidth() + "x" + mode.getHeight();
                        if (!modeList.contains(desc)) {
                            modeList.add(desc);
                        }
                    }
                }
                modes = modeList.toArray(new String[0]);
            }
            return modes;
        }

        @Override
        public String get() {
            Options opts = Minecraft.getInstance().options;
            if (opts.overrideWidth <= 0 && opts.overrideHeight <= 0) {
                return "auto";
            }
            return opts.overrideWidth + "x" + opts.overrideHeight;
        }

        @Override
        public void set(String value) {
            Options opts = Minecraft.getInstance().options;
            if ("auto".equals(value)) {
                opts.overrideWidth = 0;
                opts.overrideHeight = 0;
            } else {
                String[] parts = value.split("x");
                if (parts.length == 2) {
                    try {
                        opts.overrideWidth = Integer.parseInt(parts[0]);
                        opts.overrideHeight = Integer.parseInt(parts[1]);
                    } catch (NumberFormatException ignored) {
                        opts.overrideWidth = 0;
                        opts.overrideHeight = 0;
                    }
                }
            }
        }

        @Override public Component getLabel() { return Component.translatable(labelKey); }
        @Override public Component getTooltip() { return Component.translatable(tooltipKey); }
        @Override public SettingType getType() { return SettingType.ENUM; }
        @Override public String getSearchKey() { return labelKey; }
        public String[] getValues() { return getModes(); }
    }

    /** Wraps a mod ConfigValue<E> for enum cycling. */
    public static class ModEnumAccessor<E extends Enum<E>> implements SettingAccessor<E> {
        private final ConfigValue<E> config;
        private final String labelKey;
        private final String tooltipKey;
        private final E[] values;

        public ModEnumAccessor(ConfigValue<E> config, String labelKey, String tooltipKey, E[] values) {
            this.config = config;
            this.labelKey = labelKey;
            this.tooltipKey = tooltipKey;
            this.values = values;
        }

        @Override public E get() { return config.get(); }
        @Override public void set(E value) { config.set(value); }
        @Override public Component getLabel() { return Component.translatable(labelKey); }
        @Override public Component getTooltip() { return Component.translatable(tooltipKey); }
        @Override public SettingType getType() { return SettingType.ENUM; }
        @Override public String getSearchKey() { return labelKey; }
        public E[] getValues() { return values; }
    }

    // ============================================================
    // Category builder
    // ============================================================

    public static List<Category> buildCategories() {
        Options opts = Minecraft.getInstance().options;
        List<Category> categories = new ArrayList<>();

        // 1. General
        categories.add(buildGeneral(opts));
        // 2. Quality
        categories.add(buildQuality(opts));
        // 3. Quality++
        categories.add(buildQualityPlus(opts));
        // 4. Performance
        categories.add(buildPerformance());
        // 5. Advanced
        categories.add(buildAdvanced(opts));
        // 6. Culling
        categories.add(buildCulling());
        // 7. Shaders
        categories.add(buildShaders());
        // 8. Apple Silicon (conditional)
        if (PlatformDetector.isAppleSilicon()) {
            categories.add(buildAppleSilicon());
        }
        // 9. LOD
        categories.add(buildLod());

        return categories;
    }

    // ============================================================
    // Category definitions
    // ============================================================

    private static Category buildGeneral(Options opts) {
        List<Group> groups = new ArrayList<>();

        // Group: Resolution
        List<SettingAccessor<?>> resolution = new ArrayList<>();
        resolution.add(new ResolutionAccessor("mccs.setting.resolution", "mccs.tooltip.resolution"));
        groups.add(new Group("mccs.group.resolution", resolution));

        // Group: Distance
        List<SettingAccessor<?>> distance = new ArrayList<>();
        distance.add(new VanillaIntSliderAccessor(
                () -> opts.renderDistance(), "mccs.setting.renderDistance", "mccs.tooltip.renderDistance", 2, 32, ""));
        distance.add(new VanillaIntSliderAccessor(
                () -> opts.simulationDistance(), "mccs.setting.simulationDistance", "mccs.tooltip.simulationDistance", 5, 32, ""));
        distance.add(new VanillaDoubleSliderAccessor(
                () -> opts.gamma(), "mccs.setting.gamma", "mccs.tooltip.gamma", 0.0, 1.0, ""));
        groups.add(new Group("mccs.group.distance", distance));

        // Group: Screen
        List<SettingAccessor<?>> screen = new ArrayList<>();
        screen.add(new VanillaIntSliderAccessor(
                () -> opts.guiScale(), "mccs.setting.guiScale", "mccs.tooltip.guiScale", 0, 4, ""));
        screen.add(new VanillaToggleAccessor(
                () -> opts.fullscreen(), "mccs.setting.fullscreen", "mccs.tooltip.fullscreen"));
        screen.add(new VanillaToggleAccessor(
                () -> opts.enableVsync(), "mccs.setting.enableVsync", "mccs.tooltip.enableVsync"));
        screen.add(new VanillaIntSliderAccessor(
                () -> opts.framerateLimit(), "mccs.setting.framerateLimit", "mccs.tooltip.framerateLimit", 10, 260, "fps"));
        groups.add(new Group("mccs.group.screen", screen));

        // Group: Display
        List<SettingAccessor<?>> display = new ArrayList<>();
        display.add(new VanillaToggleAccessor(
                () -> opts.bobView(), "mccs.setting.bobView", "mccs.tooltip.bobView"));
        display.add(new VanillaEnumAccessor<>(
                () -> opts.attackIndicator(), "mccs.setting.attackIndicator", "mccs.tooltip.attackIndicator",
                net.minecraft.world.entity.HumanoidArm.class.getEnumConstants() != null ?
                        net.minecraft.client.AttackIndicatorStatus.values() : net.minecraft.client.AttackIndicatorStatus.values()));
        display.add(new VanillaToggleAccessor(
                () -> opts.showAutosaveIndicator(), "mccs.setting.showAutosaveIndicator", "mccs.tooltip.showAutosaveIndicator"));
        groups.add(new Group("mccs.group.display", display));

        return new Category("mccs.category.general", groups);
    }

    private static Category buildQuality(Options opts) {
        List<Group> groups = new ArrayList<>();

        // Group: Render Quality
        List<SettingAccessor<?>> renderQuality = new ArrayList<>();
        renderQuality.add(new VanillaEnumAccessor<>(
                () -> opts.graphicsMode(), "mccs.setting.graphicsMode", "mccs.tooltip.graphicsMode",
                net.minecraft.client.GraphicsStatus.values()));
        renderQuality.add(new VanillaToggleAccessor(
                () -> opts.ambientOcclusion(), "mccs.setting.ambientOcclusion", "mccs.tooltip.ambientOcclusion"));
        renderQuality.add(new VanillaEnumAccessor<>(
                () -> opts.cloudStatus(), "mccs.setting.cloudStatus", "mccs.tooltip.cloudStatus",
                net.minecraft.client.CloudStatus.values()));
        renderQuality.add(new VanillaEnumAccessor<>(
                () -> opts.particles(), "mccs.setting.particles", "mccs.tooltip.particles",
                net.minecraft.client.ParticleStatus.values()));
        groups.add(new Group("mccs.group.renderQuality", renderQuality));

        // Group: Textures
        List<SettingAccessor<?>> textures = new ArrayList<>();
        textures.add(new VanillaIntSliderAccessor(
                () -> opts.mipmapLevels(), "mccs.setting.mipmapLevels", "mccs.tooltip.mipmapLevels", 0, 4, ""));
        textures.add(new VanillaIntSliderAccessor(
                () -> opts.biomeBlendRadius(), "mccs.setting.biomeBlendRadius", "mccs.tooltip.biomeBlendRadius", 0, 7, ""));
        groups.add(new Group("mccs.group.textures", textures));

        // Group: Entities
        List<SettingAccessor<?>> entities = new ArrayList<>();
        entities.add(new VanillaToggleAccessor(
                () -> opts.entityShadows(), "mccs.setting.entityShadows", "mccs.tooltip.entityShadows"));
        entities.add(new VanillaDoubleSliderAccessor(
                () -> opts.entityDistanceScaling(), "mccs.setting.entityDistanceScaling", "mccs.tooltip.entityDistanceScaling", 0.5, 5.0, "x"));
        groups.add(new Group("mccs.group.entities", entities));

        return new Category("mccs.category.quality", groups);
    }

    private static Category buildQualityPlus(Options opts) {
        List<Group> groups = new ArrayList<>();

        // Group: Effects
        List<SettingAccessor<?>> effects = new ArrayList<>();
        effects.add(new VanillaDoubleSliderAccessor(
                () -> opts.screenEffectScale(), "mccs.setting.screenEffectScale", "mccs.tooltip.screenEffectScale", 0.0, 1.0, ""));
        effects.add(new VanillaDoubleSliderAccessor(
                () -> opts.fovEffectScale(), "mccs.setting.fovEffectScale", "mccs.tooltip.fovEffectScale", 0.0, 1.0, ""));
        effects.add(new VanillaDoubleSliderAccessor(
                () -> opts.darknessEffectScale(), "mccs.setting.darknessEffectScale", "mccs.tooltip.darknessEffectScale", 0.0, 1.0, ""));
        effects.add(new VanillaDoubleSliderAccessor(
                () -> opts.damageTiltStrength(), "mccs.setting.damageTiltStrength", "mccs.tooltip.damageTiltStrength", 0.0, 1.0, ""));
        effects.add(new VanillaDoubleSliderAccessor(
                () -> opts.glintSpeed(), "mccs.setting.glintSpeed", "mccs.tooltip.glintSpeed", 0.0, 1.0, ""));
        effects.add(new VanillaDoubleSliderAccessor(
                () -> opts.glintStrength(), "mccs.setting.glintStrength", "mccs.tooltip.glintStrength", 0.0, 1.0, ""));
        groups.add(new Group("mccs.group.effects", effects));

        // Group: Texture Extensions
        List<SettingAccessor<?>> texExt = new ArrayList<>();
        texExt.add(new ModToggleAccessor(ForgeConfigBridge.CTM.enableCtm, "mccs.setting.ctm.enableCtm", "mccs.tooltip.ctm.enableCtm"));
        texExt.add(new ModToggleAccessor(ForgeConfigBridge.CTM.enableHdTextures, "mccs.setting.ctm.enableHdTextures", "mccs.tooltip.ctm.enableHdTextures"));
        texExt.add(new ModIntSliderAccessor(ForgeConfigBridge.CTM.maxTextureResolution, "mccs.setting.ctm.maxTextureResolution", "mccs.tooltip.ctm.maxTextureResolution", 16, 2048, "px"));
        texExt.add(new ModToggleAccessor(ForgeConfigBridge.CTM.enableOverlayMethod, "mccs.setting.ctm.enableOverlayMethod", "mccs.tooltip.ctm.enableOverlayMethod"));
        texExt.add(new ModToggleAccessor(ForgeConfigBridge.CTM.generateMipmaps, "mccs.setting.ctm.generateMipmaps", "mccs.tooltip.ctm.generateMipmaps"));
        groups.add(new Group("mccs.group.textureExtensions", texExt));

        return new Category("mccs.category.qualityPlus", groups);
    }

    private static Category buildPerformance() {
        List<Group> groups = new ArrayList<>();

        // Group: Render Optimization
        List<SettingAccessor<?>> renderOpt = new ArrayList<>();
        renderOpt.add(new ModToggleAccessor(ForgeConfigBridge.RENDERING.enableChunkOptimization, "mccs.setting.rendering.enableChunkOptimization", "mccs.tooltip.rendering.enableChunkOptimization"));
        renderOpt.add(new ModToggleAccessor(ForgeConfigBridge.RENDERING.enableCompactVertexFormat, "mccs.setting.rendering.enableCompactVertexFormat", "mccs.tooltip.rendering.enableCompactVertexFormat"));
        renderOpt.add(new ModToggleAccessor(ForgeConfigBridge.RENDERING.enableBatchedEntityRendering, "mccs.setting.rendering.enableBatchedEntityRendering", "mccs.tooltip.rendering.enableBatchedEntityRendering"));
        renderOpt.add(new ModIntSliderAccessor(ForgeConfigBridge.RENDERING.maxChunkRebuildThreads, "mccs.setting.rendering.maxChunkRebuildThreads", "mccs.tooltip.rendering.maxChunkRebuildThreads", 0, 16, ""));
        groups.add(new Group("mccs.group.renderOptimization", renderOpt));

        // Group: Load Optimization
        List<SettingAccessor<?>> loadOpt = new ArrayList<>();
        loadOpt.add(new ModToggleAccessor(ForgeConfigBridge.PERFORMANCE.enableDynamicModelLoading, "mccs.setting.performance.enableDynamicModelLoading", "mccs.tooltip.performance.enableDynamicModelLoading"));
        loadOpt.add(new ModIntSliderAccessor(ForgeConfigBridge.PERFORMANCE.modelCacheSize, "mccs.setting.performance.modelCacheSize", "mccs.tooltip.performance.modelCacheSize", 128, 8192, ""));
        groups.add(new Group("mccs.group.loadOptimization", loadOpt));

        // Group: FPS Management
        List<SettingAccessor<?>> fpsMgmt = new ArrayList<>();
        fpsMgmt.add(new ModToggleAccessor(ForgeConfigBridge.PERFORMANCE.enableDynamicFps, "mccs.setting.performance.enableDynamicFps", "mccs.tooltip.performance.enableDynamicFps"));
        fpsMgmt.add(new ModIntSliderAccessor(ForgeConfigBridge.PERFORMANCE.unfocusedFpsLimit, "mccs.setting.performance.unfocusedFpsLimit", "mccs.tooltip.performance.unfocusedFpsLimit", 1, 60, "fps"));
        fpsMgmt.add(new ModIntSliderAccessor(ForgeConfigBridge.PERFORMANCE.minimizedFpsLimit, "mccs.setting.performance.minimizedFpsLimit", "mccs.tooltip.performance.minimizedFpsLimit", 0, 15, "fps"));
        groups.add(new Group("mccs.group.fpsManagement", fpsMgmt));

        return new Category("mccs.category.performance", groups);
    }

    private static Category buildAdvanced(Options opts) {
        List<Group> groups = new ArrayList<>();

        // Group: Chunk
        List<SettingAccessor<?>> chunk = new ArrayList<>();
        chunk.add(new VanillaEnumAccessor<>(
                () -> opts.prioritizeChunkUpdates(), "mccs.setting.prioritizeChunkUpdates", "mccs.tooltip.prioritizeChunkUpdates",
                net.minecraft.client.PrioritizeChunkUpdates.values()));
        groups.add(new Group("mccs.group.chunk", chunk));

        // Group: Memory Optimization
        List<SettingAccessor<?>> memOpt = new ArrayList<>();
        memOpt.add(new ModToggleAccessor(ForgeConfigBridge.MEMORY.enableMemoryOptimization, "mccs.setting.memory.enableMemoryOptimization", "mccs.tooltip.memory.enableMemoryOptimization"));
        memOpt.add(new ModToggleAccessor(ForgeConfigBridge.MEMORY.enableBlockStateOptimization, "mccs.setting.memory.enableBlockStateOptimization", "mccs.tooltip.memory.enableBlockStateOptimization"));
        memOpt.add(new ModToggleAccessor(ForgeConfigBridge.MEMORY.enableModelDeduplication, "mccs.setting.memory.enableModelDeduplication", "mccs.tooltip.memory.enableModelDeduplication"));
        memOpt.add(new ModToggleAccessor(ForgeConfigBridge.MEMORY.enableQuadDeduplication, "mccs.setting.memory.enableQuadDeduplication", "mccs.tooltip.memory.enableQuadDeduplication"));
        memOpt.add(new ModToggleAccessor(ForgeConfigBridge.MEMORY.enableLazyNbt, "mccs.setting.memory.enableLazyNbt", "mccs.tooltip.memory.enableLazyNbt"));
        groups.add(new Group("mccs.group.memoryOptimization", memOpt));

        // Group: Threading
        List<SettingAccessor<?>> threading = new ArrayList<>();
        threading.add(new ModIntSliderAccessor(ForgeConfigBridge.THREADING.renderThreadCount, "mccs.setting.threading.renderThreadCount", "mccs.tooltip.threading.renderThreadCount", 0, 32, ""));
        threading.add(new ModIntSliderAccessor(ForgeConfigBridge.THREADING.ioThreadCount, "mccs.setting.threading.ioThreadCount", "mccs.tooltip.threading.ioThreadCount", 0, 16, ""));
        threading.add(new ModToggleAccessor(ForgeConfigBridge.THREADING.enableParallelChunkGeneration, "mccs.setting.threading.enableParallelChunkGeneration", "mccs.tooltip.threading.enableParallelChunkGeneration"));
        groups.add(new Group("mccs.group.threading", threading));

        return new Category("mccs.category.advanced", groups);
    }

    private static Category buildCulling() {
        List<Group> groups = new ArrayList<>();

        // Group: Chunk Culling
        List<SettingAccessor<?>> chunkCull = new ArrayList<>();
        chunkCull.add(new ModToggleAccessor(ForgeConfigBridge.CULLING.enableFrustumCulling, "mccs.setting.culling.enableFrustumCulling", "mccs.tooltip.culling.enableFrustumCulling"));
        chunkCull.add(new ModToggleAccessor(ForgeConfigBridge.CULLING.enableOcclusionCulling, "mccs.setting.culling.enableOcclusionCulling", "mccs.tooltip.culling.enableOcclusionCulling"));
        groups.add(new Group("mccs.group.chunkCulling", chunkCull));

        // Group: Entity Culling
        List<SettingAccessor<?>> entityCull = new ArrayList<>();
        entityCull.add(new ModToggleAccessor(ForgeConfigBridge.CULLING.enableEntityCulling, "mccs.setting.culling.enableEntityCulling", "mccs.tooltip.culling.enableEntityCulling"));
        entityCull.add(new ModToggleAccessor(ForgeConfigBridge.CULLING.enableBlockEntityCulling, "mccs.setting.culling.enableBlockEntityCulling", "mccs.tooltip.culling.enableBlockEntityCulling"));
        entityCull.add(new ModDoubleSliderAccessor(ForgeConfigBridge.CULLING.entityCullingDistance, "mccs.setting.culling.entityCullingDistance", "mccs.tooltip.culling.entityCullingDistance", 16.0, 256.0, ""));
        groups.add(new Group("mccs.group.entityCulling", entityCull));

        // Group: Other Culling
        List<SettingAccessor<?>> otherCull = new ArrayList<>();
        otherCull.add(new ModToggleAccessor(ForgeConfigBridge.CULLING.enableParticleCulling, "mccs.setting.culling.enableParticleCulling", "mccs.tooltip.culling.enableParticleCulling"));
        otherCull.add(new ModToggleAccessor(ForgeConfigBridge.CULLING.enableLeafCulling, "mccs.setting.culling.enableLeafCulling", "mccs.tooltip.culling.enableLeafCulling"));
        groups.add(new Group("mccs.group.otherCulling", otherCull));

        return new Category("mccs.category.culling", groups);
    }

    private static Category buildShaders() {
        List<Group> groups = new ArrayList<>();

        // Group: Shader Pipeline
        List<SettingAccessor<?>> shaderPipeline = new ArrayList<>();
        shaderPipeline.add(new ModToggleAccessor(ForgeConfigBridge.SHADER.enableShaders, "mccs.setting.shader.enableShaders", "mccs.tooltip.shader.enableShaders"));
        shaderPipeline.add(new ModToggleAccessor(ForgeConfigBridge.SHADER.enableShadowPass, "mccs.setting.shader.enableShadowPass", "mccs.tooltip.shader.enableShadowPass"));
        shaderPipeline.add(new ModIntSliderAccessor(ForgeConfigBridge.SHADER.shadowMapResolution, "mccs.setting.shader.shadowMapResolution", "mccs.tooltip.shader.shadowMapResolution", 256, 8192, "px"));
        shaderPipeline.add(new ModToggleAccessor(ForgeConfigBridge.SHADER.patchGL41Compatibility, "mccs.setting.shader.patchGL41Compatibility", "mccs.tooltip.shader.patchGL41Compatibility"));
        groups.add(new Group("mccs.group.shaderPipeline", shaderPipeline));

        return new Category("mccs.category.shaders", groups);
    }

    private static Category buildAppleSilicon() {
        List<Group> groups = new ArrayList<>();

        // Group: GPU Optimization
        List<SettingAccessor<?>> gpuOpt = new ArrayList<>();
        gpuOpt.add(new ModToggleAccessor(ForgeConfigBridge.APPLE_SILICON.enableTbdrOptimization, "mccs.setting.apple.enableTbdrOptimization", "mccs.tooltip.apple.enableTbdrOptimization"));
        gpuOpt.add(new ModToggleAccessor(ForgeConfigBridge.APPLE_SILICON.enableUnifiedMemoryOptimization, "mccs.setting.apple.enableUnifiedMemoryOptimization", "mccs.tooltip.apple.enableUnifiedMemoryOptimization"));
        gpuOpt.add(new ModToggleAccessor(ForgeConfigBridge.APPLE_SILICON.enableFrontToBackSorting, "mccs.setting.apple.enableFrontToBackSorting", "mccs.tooltip.apple.enableFrontToBackSorting"));
        groups.add(new Group("mccs.group.gpuOptimization", gpuOpt));

        // Group: Scheduling
        List<SettingAccessor<?>> scheduling = new ArrayList<>();
        scheduling.add(new ModToggleAccessor(ForgeConfigBridge.THREADING.enableAppleSiliconScheduling, "mccs.setting.threading.enableAppleSiliconScheduling", "mccs.tooltip.threading.enableAppleSiliconScheduling"));
        groups.add(new Group("mccs.group.scheduling", scheduling));

        return new Category("mccs.category.appleSilicon", groups);
    }

    private static Category buildLod() {
        List<Group> groups = new ArrayList<>();

        // Group: LOD Settings
        List<SettingAccessor<?>> lodSettings = new ArrayList<>();
        lodSettings.add(new ModToggleAccessor(ForgeConfigBridge.LOD.enableLod, "mccs.setting.lod.enableLod", "mccs.tooltip.lod.enableLod"));
        lodSettings.add(new ModIntSliderAccessor(ForgeConfigBridge.LOD.lodRenderDistance, "mccs.setting.lod.lodRenderDistance", "mccs.tooltip.lod.lodRenderDistance", 32, 512, ""));
        lodSettings.add(new ModEnumAccessor<>(ForgeConfigBridge.LOD.lodDetail, "mccs.setting.lod.lodDetail", "mccs.tooltip.lod.lodDetail", LodConfig.LodDetail.values()));
        lodSettings.add(new ModToggleAccessor(ForgeConfigBridge.LOD.enableLodDatabase, "mccs.setting.lod.enableLodDatabase", "mccs.tooltip.lod.enableLodDatabase"));
        groups.add(new Group("mccs.group.lodSettings", lodSettings));

        return new Category("mccs.category.lod", groups);
    }
}
