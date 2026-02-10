package com.imperialarchitects.mccreateshader.mixin.shader;

import com.imperialarchitects.mccreateshader.shader.ShaderPackManager;
import com.imperialarchitects.mccreateshader.shader.framebuffer.FramebufferManager;
import com.imperialarchitects.mccreateshader.shader.pipeline.ShaderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Hooks into GameRenderer for shader pipeline frame management.
 *
 * Phase 2: Redirects Minecraft's 3D rendering to our scene FBO by swapping
 * mainRenderTarget.frameBufferId. This ensures MC writes color + depth directly
 * into our FBO, eliminating format-mismatch issues with glBlitFramebuffer.
 *
 * The swap persists through GUI rendering and blitToScreen() so the complete
 * frame (3D + GUI) is captured in sceneFbo. The frameBufferId is restored
 * in MinecraftShaderMixin after blitToScreen, before the pipeline runs.
 */
@Mixin(GameRenderer.class)
public class GameRendererMixin {

    /**
     * Before rendering the level: begin shader frame and redirect to scene FBO.
     */
    @Inject(method = "renderLevel", at = @At("HEAD"))
    private void mccs$onRenderLevelStart(float partialTick, long nanoTime,
                                          PoseStack poseStack, CallbackInfo ci) {
        ShaderPackManager manager = ShaderPackManager.getInstance();
        if (!manager.isShadersActive()) return;

        ShaderPipeline pipeline = manager.getActivePipeline();
        FramebufferManager fbManager = manager.getFramebufferManager();
        Minecraft mc = Minecraft.getInstance();
        RenderTarget mainTarget = mc.getMainRenderTarget();

        pipeline.beginFrame();

        // Save original FBO ID and redirect to scene FBO
        pipeline.setSavedMainFboId(mainTarget.frameBufferId);
        mainTarget.frameBufferId = fbManager.getSceneFbo();

        // Clear scene FBO with MRT draw buffers.
        // MC's single-output shaders only write to attachment 0 (others are unaffected).
        // Our gbuffers programs can write to all 4 attachments (color, normals, specular, etc.)
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fbManager.getSceneFbo());
        GL20.glDrawBuffers(new int[]{
                GL30.GL_COLOR_ATTACHMENT0, GL30.GL_COLOR_ATTACHMENT1,
                GL30.GL_COLOR_ATTACHMENT2, GL30.GL_COLOR_ATTACHMENT3
        });
        GL11.glClearColor(0, 0, 0, 0);
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);

        // Bind via mainRenderTarget so MC's state tracking stays consistent
        mainTarget.bindWrite(true);

        // Mark that we're in level rendering phase (gbuffers interception active)
        pipeline.setInLevelRender(true);
    }

    /**
     * After rendering the level: capture matrices and environment data.
     * Note: frameBufferId is NOT restored here — it stays swapped so GUI
     * rendering also goes to sceneFbo (captured alongside the 3D scene).
     */
    @Inject(method = "renderLevel", at = @At("RETURN"))
    private void mccs$onRenderLevelEnd(float partialTick, long nanoTime,
                                        PoseStack poseStack, CallbackInfo ci) {
        ShaderPackManager manager = ShaderPackManager.getInstance();
        if (!manager.isShadersActive()) return;

        ShaderPipeline pipeline = manager.getActivePipeline();
        Minecraft mc = Minecraft.getInstance();
        Camera camera = mc.gameRenderer.getMainCamera();
        ClientLevel level = mc.level;

        if (level == null) return;

        // Capture modelView and projection matrices from RenderSystem
        float[] modelView = mccs$matrixToArray(RenderSystem.getModelViewMatrix());
        float[] projection = mccs$matrixToArray(RenderSystem.getProjectionMatrix());

        // Camera position
        float camX = (float) camera.getPosition().x;
        float camY = (float) camera.getPosition().y;
        float camZ = (float) camera.getPosition().z;

        // Sun angle: Minecraft's celestial angle (0.0 = noon, 0.5 = midnight)
        float celestialAngle = level.getTimeOfDay(partialTick);
        float sunAngle = celestialAngle * (float) (Math.PI * 2.0);

        // World time and weather
        long worldTime = level.getDayTime();
        float rainStrength = level.getRainLevel(partialTick);
        float wetness = level.getRainLevel(partialTick); // wetness accumulates but we approximate

        pipeline.captureFrameData(modelView, projection,
                camX, camY, camZ,
                sunAngle, worldTime,
                rainStrength, wetness);

        // End level render phase — GUI rendering after this uses MC's normal shaders
        pipeline.setInLevelRender(false);

        // Set drawBuffers to single attachment for GUI rendering
        // (MC's shaders only output to gl_FragData[0] → colortex0)
        GL20.glDrawBuffers(new int[]{GL30.GL_COLOR_ATTACHMENT0});
    }

    /**
     * Handle window resize to update framebuffers.
     */
    @Inject(method = "resize", at = @At("TAIL"))
    private void mccs$onResize(int width, int height, CallbackInfo ci) {
        ShaderPackManager.getInstance().onResize(width, height);
    }

    @Unique
    private static float[] mccs$matrixToArray(Matrix4f matrix) {
        float[] arr = new float[16];
        matrix.get(arr);
        return arr;
    }
}
