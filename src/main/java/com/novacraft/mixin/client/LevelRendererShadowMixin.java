package com.novacraft.mixin.client;

import com.novacraft.client.shader.pack.ShaderPackManager;
import com.novacraft.client.shader.framebuffer.FramebufferManager;
import com.novacraft.client.shader.pipeline.ShaderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.RenderType;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.slf4j.Logger;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Hooks into LevelRenderer to execute the shadow pass before terrain rendering.
 *
 * Injection point: before the first renderChunkLayer() call in renderLevel().
 * At this point, chunk sections are compiled and frustum-culled, ready for rendering.
 *
 * Shadow pass flow:
 * 1. Compute shadow matrices (orthographic from sun direction)
 * 2. Save GL state (viewport, FBO)
 * 3. Bind shadow FBO and set shadow viewport
 * 4. Mark shadow pass active (ShaderBridge skips gbuffers interception)
 * 5. Render solid/cutout terrain from sun perspective using shadow matrices
 * 6. Restore GL state and re-bind scene FBO
 *
 * Note: Uses the main camera's frustum for shadow rendering (chunks visible to player only).
 * This is acceptable for the shadow distance range and matches many shader pack expectations.
 */
@Mixin(LevelRenderer.class)
public abstract class LevelRendererShadowMixin {

    @Unique
    private static final Logger mccs$logger = LogUtils.getLogger();

    @Shadow
    private void renderChunkLayer(RenderType renderType, PoseStack poseStack,
                                    double x, double y, double z, Matrix4f projection) {
    }

    @Inject(
            method = "renderLevel",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/LevelRenderer;renderChunkLayer(Lnet/minecraft/client/renderer/RenderType;Lcom/mojang/blaze3d/vertex/PoseStack;DDDLorg/joml/Matrix4f;)V",
                    ordinal = 0
            )
    )
    private void mccs$executeShadowPass(PoseStack poseStack, float partialTick,
                                         long finishNanoTime, boolean renderBlockOutline,
                                         Camera camera, GameRenderer gameRenderer,
                                         LightTexture lightTexture, Matrix4f projectionMatrix,
                                         CallbackInfo ci) {
        ShaderPackManager manager = ShaderPackManager.getInstance();
        if (!manager.isShadersActive()) return;

        ShaderPipeline pipeline = manager.getActivePipeline();
        if (!pipeline.isFrameActive()) return;
        if (pipeline.getShadowProgram() == null) return;

        ClientLevel level = Minecraft.getInstance().level;
        if (level == null) return;

        FramebufferManager fbManager = manager.getFramebufferManager();
        float celestialAngle = level.getTimeOfDay(partialTick);

        // Compute shadow matrices from sun direction
        pipeline.computeShadowMatrices(celestialAngle);

        // Save current GL state
        int[] savedViewport = new int[4];
        GL11.glGetIntegerv(GL11.GL_VIEWPORT, savedViewport);

        Minecraft mc = Minecraft.getInstance();
        RenderTarget mainTarget = mc.getMainRenderTarget();

        // CRITICAL: Temporarily swap mainRenderTarget.frameBufferId to the shadow FBO.
        // MC's renderChunkLayer() internally calls mainRenderTarget.bindWrite() which
        // rebinds whatever mainRenderTarget.frameBufferId points to. Without this swap,
        // shadow rendering writes to the scene FBO instead of the shadow FBO, producing
        // an empty shadow map and causing light shafts to penetrate through all blocks.
        int prevMainFboId = mainTarget.frameBufferId;
        int shadowFbo = fbManager.getShadowFbo();
        mainTarget.frameBufferId = shadowFbo;

        // Also save/swap viewport dimensions so bindWrite(true) sets correct viewport
        int prevWidth = mainTarget.width;
        int prevHeight = mainTarget.height;
        int shadowSize = fbManager.getShadowMapSize();
        mainTarget.width = shadowSize;
        mainTarget.height = shadowSize;

        try {
            // Mark shadow pass active (prevents gbuffers interception in ShaderBridge)
            pipeline.setShadowPassActive(true);

            // Bind shadow FBO, set viewport and clear
            fbManager.bindShadowFbo();
            fbManager.clearShadowFbo();
            GL20.glDrawBuffers(new int[]{GL30.GL_COLOR_ATTACHMENT0, GL30.GL_COLOR_ATTACHMENT1});

            // Enable depth test and writing for shadow depth
            GL11.glEnable(GL11.GL_DEPTH_TEST);
            GL11.glDepthMask(true);
            GL11.glDepthFunc(GL11.GL_LEQUAL);

            // Disable blend — shadow pass only needs depth, blend is irrelevant
            GL11.glDisable(GL11.GL_BLEND);

            // Create shadow PoseStack with shadow model-view matrix
            PoseStack shadowPoseStack = new PoseStack();
            float[] shadowMV = pipeline.getShadowModelViewMatrix();
            Matrix4f shadowMVMatrix = new Matrix4f().set(shadowMV);
            shadowPoseStack.last().pose().set(shadowMVMatrix);
            shadowPoseStack.last().normal().set(new Matrix3f().set(shadowMVMatrix));

            // Shadow projection matrix
            float[] shadowProj = pipeline.getShadowProjectionMatrix();
            Matrix4f shadowProjMatrix = new Matrix4f().set(shadowProj);

            // Camera position for chunk offset calculation (same as main render)
            double camX = camera.getPosition().x;
            double camY = camera.getPosition().y;
            double camZ = camera.getPosition().z;

            // Render terrain into shadow map from sun perspective.
            // mainRenderTarget.frameBufferId is now shadowFbo, so any internal
            // bindWrite() calls correctly target the shadow FBO.
            renderChunkLayer(RenderType.solid(), shadowPoseStack, camX, camY, camZ, shadowProjMatrix);
            renderChunkLayer(RenderType.cutoutMipped(), shadowPoseStack, camX, camY, camZ, shadowProjMatrix);
            renderChunkLayer(RenderType.cutout(), shadowPoseStack, camX, camY, camZ, shadowProjMatrix);

            if (pipeline.getFrameCounter() <= 3) {
                // Verify shadow depth was written by sampling center pixel
                GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, shadowFbo);
                float[] depthPixel = new float[1];
                GL11.glReadPixels(shadowSize / 2, shadowSize / 2, 1, 1,
                        GL11.GL_DEPTH_COMPONENT, GL11.GL_FLOAT, depthPixel);
                int glErr = GL11.glGetError();
                mccs$logger.info("[MCCS] Shadow pass: celestial={}, shadowMap={}x{}, centerDepth={}, glErr={}",
                        celestialAngle, shadowSize, shadowSize, depthPixel[0],
                        glErr == 0 ? "none" : "0x" + Integer.toHexString(glErr));
            }
        } finally {
            // Always restore state, even if shadow rendering throws
            pipeline.setShadowPassActive(false);

            // Restore mainRenderTarget to scene FBO
            mainTarget.frameBufferId = prevMainFboId;
            mainTarget.width = prevWidth;
            mainTarget.height = prevHeight;
        }

        // Restore scene FBO with single draw buffer.
        // GameRendererMixin set single {ATTACHMENT0} after clearing to prevent non-intercepted
        // MC rendering from writing undefined values to colortex1+ (normals, specular).
        // ShaderBridge sets proper DRAWBUFFERS when gbuffers programs bind.
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fbManager.getSceneFbo());
        GL11.glViewport(savedViewport[0], savedViewport[1], savedViewport[2], savedViewport[3]);
        GL20.glDrawBuffers(new int[]{ GL30.GL_COLOR_ATTACHMENT0 });

        // Re-bind via mainRenderTarget for MC's state tracking consistency
        mainTarget.bindWrite(true);
    }
}
