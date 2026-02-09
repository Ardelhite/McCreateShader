package com.imperialarchitects.mccreateshader.mixin;

import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Mixin config plugin for conditional mixin loading.
 * Detects conflicting mods (Create/Flywheel, Sodium/Embeddium, Iris) and
 * disables mixins that would conflict.
 */
public class MixinPlugin implements IMixinConfigPlugin {

    private static boolean flywheelPresent;
    private static boolean sodiumPresent;
    private static boolean irisPresent;
    private static boolean ctmModPresent;
    private static boolean isAppleSilicon;

    @Override
    public void onLoad(String mixinPackage) {
        // Detect conflicting mods at early loading stage
        flywheelPresent = isClassPresent("com.jozufozu.flywheel.Flywheel");
        sodiumPresent = isClassPresent("me.jellysquid.mods.sodium.client.SodiumClientMod")
                || isClassPresent("org.embeddedt.embeddium.impl.Embeddium");
        irisPresent = isClassPresent("net.coderbot.iris.Iris")
                || isClassPresent("net.irisshaders.iris.Iris");
        ctmModPresent = isClassPresent("team.chisel.ctm.CTM")
                || isClassPresent("me.pepperbell.continuity.Continuity");

        // Detect Apple Silicon (early detection without PlatformDetector which loads later)
        String osName = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        isAppleSilicon = (osName.contains("mac") || osName.contains("darwin"))
                && (arch.contains("aarch64") || arch.contains("arm64"));

        if (flywheelPresent) {
            log("Flywheel/Create detected — disabling conflicting rendering mixins");
        }
        if (sodiumPresent) {
            log("Sodium/Embeddium detected — disabling chunk rendering mixins");
        }
        if (irisPresent) {
            log("Iris/Oculus detected — disabling shader pipeline mixins");
        }
        if (ctmModPresent) {
            log("CTM/Continuity mod detected — disabling CTM mixins");
        }
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        // Disable chunk rendering mixins if Sodium/Embeddium is present
        if (sodiumPresent && mixinClassName.contains(".mixin.rendering.")) {
            return false;
        }

        // Disable shader pipeline mixins if Iris/Oculus is present
        if (irisPresent && mixinClassName.contains(".mixin.shader.")) {
            return false;
        }

        // Disable entity/block rendering mixins that conflict with Flywheel
        if (flywheelPresent && mixinClassName.contains(".mixin.rendering.")
                && (mixinClassName.contains("Entity") || mixinClassName.contains("BlockEntity"))) {
            return false;
        }

        // Disable CTM mixins if a dedicated CTM mod is present
        if (ctmModPresent && mixinClassName.contains(".mixin.ctm.")) {
            return false;
        }

        // Disable Apple Silicon mixins on non-Apple platforms
        if (!isAppleSilicon && mixinClassName.contains(".mixin.apple.")) {
            return false;
        }

        return true;
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }

    private static boolean isClassPresent(String className) {
        try {
            Class.forName(className, false, MixinPlugin.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    private static void log(String message) {
        System.out.println("[McCreateShader/MixinPlugin] " + message);
    }

    public static boolean isFlywheelPresent() { return flywheelPresent; }
    public static boolean isSodiumPresent() { return sodiumPresent; }
    public static boolean isIrisPresent() { return irisPresent; }
    public static boolean isCtmModPresent() { return ctmModPresent; }
}
