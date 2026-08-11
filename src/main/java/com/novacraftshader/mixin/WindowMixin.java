package com.novacraftshader.mixin;

import com.mojang.blaze3d.platform.Window;
import com.novacraftshader.integration.VulkanWindowMode;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Creates the game window without an OpenGL context.
 *
 * <p>Only applied when {@code novacraftshader.window.vulkan} is set -- the
 * mixin config plugin refuses it otherwise, so a default launch loads
 * {@code Window} exactly as shipped. See {@link VulkanWindowMode} for the
 * design; the three touch points here are the whole extent of the swap:
 *
 * <ol>
 *   <li>the {@code GLFW_CLIENT_API} hint becomes {@code GLFW_NO_API} just
 *       before the window is created (with FML's early window control off,
 *       creation honours whatever hints are current);</li>
 *   <li>the {@code glfwMakeContextCurrent} on the new window -- which would
 *       throw, as there is no context -- becomes the creation of the hidden
 *       shadow GL window whose context takes its place;</li>
 *   <li>{@code glfwSwapInterval} stops touching the shadow context and is
 *       recorded as the vsync wish for the Vulkan presenter.</li>
 * </ol>
 */
@Mixin(Window.class)
public abstract class WindowMixin {

    @Inject(method = "<init>", at = @At(value = "INVOKE",
            target = "Lnet/neoforged/fml/loading/ImmediateWindowHandler;setupMinecraftWindow("
                    + "Ljava/util/function/IntSupplier;Ljava/util/function/IntSupplier;"
                    + "Ljava/util/function/Supplier;Ljava/util/function/LongSupplier;)J"),
            remap = false)
    private void novacraftshader$requestNoApi(CallbackInfo ci) {
        // Overrides the GLFW_OPENGL_API the vanilla hints just set. Hints are
        // global GLFW state, so last write before creation wins. After a
        // recorded failure this answers false and the window stays GL -- the
        // launch-time OpenGL fallback.
        if (VulkanWindowMode.beginWindowCreation()) {
            GLFW.glfwWindowHint(GLFW.GLFW_CLIENT_API, GLFW.GLFW_NO_API);
        }
    }

    @Redirect(method = "<init>", at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/glfw/GLFW;glfwMakeContextCurrent(J)V"))
    private void novacraftshader$shadowContext(long window) {
        VulkanWindowMode.installShadowContext(window);
    }

    @Redirect(method = "updateVsync", at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/glfw/GLFW;glfwSwapInterval(I)V"))
    private void novacraftshader$vsyncToPresenter(int interval) {
        VulkanWindowMode.setVsyncRequested(interval != 0);
    }
}
