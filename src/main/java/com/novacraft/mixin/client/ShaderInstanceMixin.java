package com.novacraft.mixin.client;

import net.minecraft.client.renderer.ShaderInstance;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Mixin for ShaderInstance.
 *
 * NOTE: Gbuffers shader interception was previously done here by cancelling
 * apply()/clear() and swapping to our program. This failed on macOS Metal
 * because the VAO was not yet bound when we swapped programs, causing
 * GL_INVALID_OPERATION (validation: "No vertex array object bound").
 *
 * Gbuffers interception is now handled in VertexBufferMixin, which injects
 * AFTER the VAO and vertex format are set up (between setupBufferState()
 * and the draw call). See VertexBufferMixin for the current implementation.
 */
@Mixin(ShaderInstance.class)
public class ShaderInstanceMixin {
    // Gbuffers interception moved to VertexBufferMixin.
    // This class is kept for potential future ShaderInstance hooks.
}
