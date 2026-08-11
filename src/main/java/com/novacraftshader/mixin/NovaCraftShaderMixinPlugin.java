package com.novacraftshader.mixin;

import com.novacraftshader.DevMode;
import com.novacraftshader.graphics.RenderPath;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

/**
 * Decides whether this mod's mixins apply at all.
 *
 * <p>Project plan section 9.1: the presence of this mod must not force a
 * renderer mixin. This is where that is enforced, and it is enforced at the
 * only place where it can be true rather than nearly true. A mixin that applies
 * and then checks a flag has already rewritten {@code LevelRenderer}: the
 * injection points are in the bytecode, the class hash has changed, and any
 * other mod computing an offset into that method is looking at a different
 * method. Refusing here means the class is loaded exactly as Minecraft shipped
 * it.
 *
 * <p>The consequence is that the switch is a launch-time one. There is no way
 * to turn interception on in a running game, because by then the class has been
 * loaded untransformed. That is the correct trade: the default has to be the
 * safe one, and a developer who wants the other behaviour can pass a property.
 */
public final class NovaCraftShaderMixinPlugin implements IMixinConfigPlugin {

    /** Read once. Mixin asks per target class and the answer cannot change. */
    private boolean interceptionEnabled;
    private boolean vulkanWindowEnabled;
    private boolean sodiumMirrorEnabled;

    @Override
    public void onLoad(String mixinPackage) {
        interceptionEnabled = DevMode.isRenderInterceptionEnabled();
        vulkanWindowEnabled = DevMode.isVulkanWindowEnabled();
        if (interceptionEnabled || vulkanWindowEnabled) {
            RenderPath.markIntercepting();
        }
        sodiumMirrorEnabled = vulkanWindowEnabled && anchoredSodiumPresent();
        // No logger here: this runs during class loading, before the mod's own
        // logging is set up. The state is reported by dump-renderpath instead,
        // which is where a test looks anyway.
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        // Two gates. The window-swap group (window creation, the flip seam,
        // the terrain mirror taps) rides on the Vulkan-window property; the
        // LevelRenderer seam is shared -- suppression experiments use it alone,
        // and the window mode needs it to record the terrain pass.
        if (mixinClassName.contains(".Sodium")) {
            // The mesh-mirror mixins are a patch against the pinned Sodium
            // surface. Any other version -- or no Sodium -- refuses here, and
            // the game draws exactly as it would without them.
            return sodiumMirrorEnabled;
        }
        if (mixinClassName.endsWith(".WindowMixin")
                || mixinClassName.endsWith(".RenderSystemMixin")
                || mixinClassName.endsWith(".VertexBufferMixin")
                || mixinClassName.endsWith(".BufferUploaderMixin")) {
            return vulkanWindowEnabled;
        }
        // LevelRendererMixin casts its owner to LevelRendererAccessor, so the
        // accessor must be applied whenever the seam is.
        return interceptionEnabled || vulkanWindowEnabled;
    }

    /**
     * Whether the loaded Sodium is the 0.7/0.8 line these mixins were built
     * against. Metadata only -- loading Sodium classes here, during the mixin
     * phase, would race its own transformation.
     */
    private static boolean anchoredSodiumPresent() {
        try {
            var modFile = net.neoforged.fml.loading.LoadingModList.get()
                    .getModFileById("sodium");
            if (modFile == null) {
                return false;
            }
            String version = modFile.getMods().get(0).getVersion().toString();
            return version.startsWith("0.7.") || version.startsWith("0.8.");
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass,
                         String mixinClassName, IMixinInfo mixinInfo) {
    }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass,
                          String mixinClassName, IMixinInfo mixinInfo) {
    }
}
