package com.novacraft.mixin.client;

import com.novacraft.client.shader.pack.ShaderPackManager;
import com.novacraft.client.shader.pipeline.ShaderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.shaders.ProgramManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.system.MemoryStack;
import org.slf4j.Logger;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.nio.FloatBuffer;

/**
 * Replaces MC's shader-based blitToScreen with a direct glBlitFramebuffer
 * when shaders are active.
 *
 * MC's blitToScreen uses ShaderInstance.apply() + BufferUploader.draw(), which
 * relies on GlStateManager caches being perfectly in sync. Our pipeline uses
 * direct GL calls that bypass these caches. Despite resync efforts in
 * GameRendererMixin RETURN, subtle mismatches can cause blitToScreen's shader
 * to silently fail (no fragments produced → frozen screen).
 *
 * glBlitFramebuffer is a single GPU-side copy that doesn't depend on any shader
 * program, vertex buffer, or state cache — the most reliable way to get pipeline
 * output to the screen.
 */
@Mixin(Minecraft.class)
public class MinecraftShaderMixin {

    @Unique
    private static final Logger mccs$logger = LogUtils.getLogger();

    @Unique
    private int mccs$blitDiagLogCount = 0;

    @Redirect(
            method = "runTick",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/pipeline/RenderTarget;blitToScreen(II)V"
            )
    )
    private void mccs$redirectBlitToScreen(RenderTarget target, int width, int height) {
        ShaderPackManager manager = ShaderPackManager.getInstance();
        if (!manager.isShadersActive()) {
            target.blitToScreen(width, height);
            return;
        }

        // When no world is loaded (title screen, loading screens), fall back to
        // vanilla blit. The shader pipeline only produces output during renderLevel(),
        // which doesn't run outside a world. Without this check, glBlitFramebuffer
        // copies stale shader output onto the title screen indefinitely.
        Minecraft mc = (Minecraft)(Object) this;
        if (mc.level == null) {
            target.blitToScreen(width, height);
            return;
        }

        ShaderPipeline pipeline = manager.getActivePipeline();

        // Safety restore: if savedFboId is still set, GameRendererMixin didn't run
        int savedFboId = pipeline.getSavedMainFboId();
        if (savedFboId >= 0) {
            mccs$logger.warn("[MCCS] Safety restore: FBO {} was not restored by pipeline", savedFboId);
            target.frameBufferId = savedFboId;
            pipeline.setSavedMainFboId(-1);
        }

        // Resync GlStateManager cache for clean state
        ProgramManager.glUseProgram(0);
        RenderSystem.disableBlend();
        RenderSystem.disableDepthTest();
        RenderSystem.depthMask(false);
        RenderSystem.colorMask(true, true, true, true);
        RenderSystem.activeTexture(GL13.GL_TEXTURE0);

        // Drain accumulated GL errors
        while (GL11.glGetError() != 0) { /* drain */ }

        // Diagnostic: sample pixel from mainRenderTarget center to verify content
        if (mccs$blitDiagLogCount < 5) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, target.frameBufferId);
                FloatBuffer pixel = stack.mallocFloat(4);
                GL11.glReadPixels(target.width / 2, target.height / 2, 1, 1,
                        GL11.GL_RGBA, GL11.GL_FLOAT, pixel);
                mccs$logger.info("[MCCS] Pre-blit pixel@center(FBO {}): RGBA=({}, {}, {}, {})",
                        target.frameBufferId,
                        pixel.get(0), pixel.get(1), pixel.get(2), pixel.get(3));
            }

            mccs$logger.info("[MCCS] Pre-blit: frame={}, target.fboId={}, colorTexId={}, size={}x{}→{}x{}",
                    pipeline.getFrameCounter(),
                    target.frameBufferId, target.getColorTextureId(),
                    target.width, target.height, width, height);
            mccs$blitDiagLogCount++;
        }

        // Manual blit: copy mainRenderTarget → FBO 0 (screen) via glBlitFramebuffer.
        // This bypasses MC's shader-based blit entirely, avoiding all GlStateManager
        // cache issues. glBlitFramebuffer is a direct GPU copy operation.
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, target.frameBufferId);
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, 0);
        GL11.glViewport(0, 0, width, height);
        GL30.glBlitFramebuffer(
                0, 0, target.width, target.height,
                0, 0, width, height,
                GL11.GL_COLOR_BUFFER_BIT, GL11.GL_LINEAR
        );

        // Restore framebuffer binding
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);

        // Log any blit errors on first frames
        int err = GL11.glGetError();
        if (err != 0 && pipeline.getFrameCounter() <= 10) {
            mccs$logger.error("[MCCS] GL error after manual blit: 0x{}", Integer.toHexString(err));
        }

        // Post-blit verification: read pixel from FBO 0 to confirm blit wrote to screen
        if (mccs$blitDiagLogCount < 5) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, 0);
                FloatBuffer pixel = stack.mallocFloat(4);
                GL11.glReadPixels(width / 2, height / 2, 1, 1,
                        GL11.GL_RGBA, GL11.GL_FLOAT, pixel);
                mccs$logger.info("[MCCS] Post-blit pixel@center(FBO 0): RGBA=({}, {}, {}, {})",
                        pixel.get(0), pixel.get(1), pixel.get(2), pixel.get(3));
            }
        }
    }
}
