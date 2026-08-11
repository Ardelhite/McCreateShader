package com.novacraftshader.mixin;

import com.mojang.blaze3d.systems.RenderSystem;
import com.novacraftshader.integration.VulkanWindowMode;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Routes the end-of-frame swap through the Vulkan window mode.
 *
 * <p>{@code RenderSystem.flipFrame} is where the game presents: it swaps the
 * window's buffers between two event polls. In Vulkan-window mode the game
 * window has no buffers to swap -- {@code glfwSwapBuffers} on a
 * {@code GLFW_NO_API} window is a GLFW error -- so the call becomes
 * {@link VulkanWindowMode#flip}: pump the shadow GL context, then let the
 * presenter put the frame on the visible window. Applied only when the mode
 * is requested; see the mixin config plugin.
 */
@Mixin(RenderSystem.class)
public abstract class RenderSystemMixin {

    @Redirect(method = "flipFrame", at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/glfw/GLFW;glfwSwapBuffers(J)V"))
    private static void novacraftshader$vulkanFlip(long window) {
        VulkanWindowMode.flip(window);
    }
}
