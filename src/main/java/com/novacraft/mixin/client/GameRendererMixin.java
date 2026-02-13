package com.novacraft.mixin.client;

import com.novacraft.client.shader.pack.ShaderPackManager;
import com.novacraft.client.shader.framebuffer.FramebufferManager;
import com.novacraft.client.shader.pipeline.ShaderBridge;
import com.novacraft.client.shader.pipeline.ShaderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.Vec3;
import com.mojang.logging.LogUtils;
import org.joml.Matrix4f;
import com.mojang.blaze3d.platform.GlStateManager;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.slf4j.Logger;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Hooks into GameRenderer for shader pipeline frame management.
 *
 * Iris-style architecture:
 * 1. HEAD of renderLevel: swap mainRenderTarget.frameBufferId → sceneFbo
 * 2. MC renders 3D scene into sceneFbo (thinks it's mainRenderTarget)
 * 3. RETURN of renderLevel: restore FBO, run full pipeline (deferred → composite → final),
 *    write output to MC's original mainRenderTarget FBO
 * 4. MC renders GUI on top of pipeline output (to mainRenderTarget)
 * 5. MC's blitToScreen() copies mainRenderTarget → FBO 0 → display
 *
 * This approach ensures the pipeline output is visible because MC's own
 * blitToScreen handles the final display, avoiding macOS Metal issues
 * with direct writes to FBO 0.
 */
@Mixin(GameRenderer.class)
public class GameRendererMixin {

    @Shadow private void bobHurt(PoseStack poseStack, float partialTick) {}
    @Shadow private void bobView(PoseStack poseStack, float partialTick) {}

    @Unique
    private static final Logger mccs$LOGGER = LogUtils.getLogger();

    /**
     * Before rendering the level: begin shader frame and redirect to scene FBO.
     */
    @Inject(method = "renderLevel", at = @At("HEAD"))
    private void mccs$onRenderLevelStart(DeltaTracker deltaTracker, CallbackInfo ci) {
        ShaderPackManager manager = ShaderPackManager.getInstance();

        // Process deferred shader load/unload BEFORE any FBO swap.
        manager.processPendingActions();

        if (!manager.isShadersActive()) return;

        ShaderPipeline pipeline = manager.getActivePipeline();
        FramebufferManager fbManager = manager.getFramebufferManager();
        Minecraft mc = Minecraft.getInstance();
        RenderTarget mainTarget = mc.getMainRenderTarget();

        pipeline.beginFrame();

        // Save original FBO ID and redirect to scene FBO
        pipeline.setSavedMainFboId(mainTarget.frameBufferId);
        mainTarget.frameBufferId = fbManager.getSceneFbo();

        // Clear ALL scene FBO color attachments (0-7) and depth.
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fbManager.getSceneFbo());
        GL20.glDrawBuffers(new int[]{
                GL30.GL_COLOR_ATTACHMENT0, GL30.GL_COLOR_ATTACHMENT1,
                GL30.GL_COLOR_ATTACHMENT2, GL30.GL_COLOR_ATTACHMENT3,
                GL30.GL_COLOR_ATTACHMENT4, GL30.GL_COLOR_ATTACHMENT5,
                GL30.GL_COLOR_ATTACHMENT6, GL30.GL_COLOR_ATTACHMENT7
        });
        GL11.glClearColor(0, 0, 0, 0);
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);

        // Initialize colortex1 and colortex6 with default normals (facing camera).
        GL30.glClearBufferfv(GL11.GL_COLOR, 1, new float[]{0.5f, 0.5f, 1.0f, 1.0f});
        GL30.glClearBufferfv(GL11.GL_COLOR, 6, new float[]{0.5f, 0.5f, 1.0f, 1.0f});

        // Reset to single draw buffer
        GL20.glDrawBuffers(new int[]{GL30.GL_COLOR_ATTACHMENT0});

        // Bind via mainRenderTarget so MC's state tracking stays consistent
        mainTarget.bindWrite(true);

        // Mark that we're in level rendering phase (gbuffers interception active)
        pipeline.setInLevelRender(true);

        if (pipeline.getFrameCounter() <= 3) {
            mccs$LOGGER.info("[MCCS] Frame {} renderLevel start: sceneFbo={}, savedFbo={}",
                    pipeline.getFrameCounter(), fbManager.getSceneFbo(), pipeline.getSavedMainFboId());
        }
    }

    /**
     * Cancel view bobbing when shaders are active and capture clean camera matrix.
     */
    @Redirect(method = "renderLevel",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/GameRenderer;bobHurt(Lcom/mojang/blaze3d/vertex/PoseStack;F)V"))
    private void mccs$redirectBobHurt(GameRenderer instance, PoseStack poseStack, float partialTick2) {
        ShaderPackManager manager = ShaderPackManager.getInstance();
        if (!manager.isShadersActive()) {
            // No shaders: call original bobHurt
            bobHurt(poseStack, partialTick2);
            return;
        }

        Camera camera = Minecraft.getInstance().gameRenderer.getMainCamera();
        Matrix4f clean = new Matrix4f();
        clean.rotationX((float) Math.toRadians(camera.getXRot()));
        clean.rotateY((float) Math.toRadians(camera.getYRot() + 180.0f));
        ShaderBridge.getInstance().captureCleanCameraMatrix(clean);

        if (manager.getActivePipeline().getFrameCounter() <= 3) {
            float[] arr = new float[16];
            clean.get(arr);
            mccs$LOGGER.info("[MCCS] Cancelled bobHurt, clean camera: pitch={}, yaw={}, mv[0..3]={},{},{},{}",
                    camera.getXRot(), camera.getYRot(), arr[0], arr[1], arr[2], arr[3]);
        }
    }

    /**
     * Cancel view bobbing (bobView) when shaders are active.
     */
    @Redirect(method = "renderLevel",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/GameRenderer;bobView(Lcom/mojang/blaze3d/vertex/PoseStack;F)V"))
    private void mccs$redirectBobView(GameRenderer instance, PoseStack poseStack, float partialTick2) {
        if (ShaderPackManager.getInstance().isShadersActive()) {
            return; // Skip bobView — PoseStack stays clean
        }
        bobView(poseStack, partialTick2);
    }

    /**
     * After rendering the level: capture matrices, execute full shader pipeline,
     * write output to mainRenderTarget, then let MC render GUI on top.
     */
    @Inject(method = "renderLevel", at = @At("RETURN"))
    private void mccs$onRenderLevelEnd(DeltaTracker deltaTracker, CallbackInfo ci) {
        ShaderPackManager manager = ShaderPackManager.getInstance();
        if (!manager.isShadersActive()) return;

        float partialTick = deltaTracker.getGameTimeDeltaPartialTick(false);

        ShaderPipeline pipeline = manager.getActivePipeline();
        FramebufferManager fbManager = manager.getFramebufferManager();
        Minecraft mc = Minecraft.getInstance();
        RenderTarget mainTarget = mc.getMainRenderTarget();
        int frame = pipeline.getFrameCounter();

        Camera camera = mc.gameRenderer.getMainCamera();
        ClientLevel level = mc.level;

        if (level == null) return;

        // Capture modelView and projection matrices.
        float[] modelView;
        float[] projection;
        ShaderBridge bridge = ShaderBridge.getInstance();
        float[] cleanMV = bridge.getCleanCameraView();
        float[] bridgeMV = bridge.getFrameCameraView();
        float[] bridgeProj = bridge.getFrameCameraProjection();
        if (cleanMV != null) {
            modelView = new float[16];
            System.arraycopy(cleanMV, 0, modelView, 0, 16);
            if (bridgeProj != null) {
                projection = new float[16];
                System.arraycopy(bridgeProj, 0, projection, 0, 16);
            } else {
                projection = mccs$matrixToArray(RenderSystem.getProjectionMatrix());
            }
            if (frame <= 3) {
                mccs$LOGGER.info("[MCCS] Frame {} captureFrameData: using CLEAN (no-bob) matrix (mv[0..3]={},{},{},{})",
                        frame, modelView[0], modelView[1], modelView[2], modelView[3]);
            }
        } else if (bridgeMV != null) {
            modelView = new float[16];
            projection = new float[16];
            System.arraycopy(bridgeMV, 0, modelView, 0, 16);
            System.arraycopy(bridgeProj, 0, projection, 0, 16);
            if (frame <= 3) {
                mccs$LOGGER.info("[MCCS] Frame {} captureFrameData: using BRIDGE matrices (mv[0..3]={},{},{},{})",
                        frame, modelView[0], modelView[1], modelView[2], modelView[3]);
            }
        } else {
            modelView = mccs$matrixToArray(RenderSystem.getModelViewMatrix());
            projection = mccs$matrixToArray(RenderSystem.getProjectionMatrix());
            if (frame <= 3) {
                mccs$LOGGER.info("[MCCS] Frame {} captureFrameData: using RENDERSYSTEM matrices (mv[0..3]={},{},{},{})",
                        frame, modelView[0], modelView[1], modelView[2], modelView[3]);
            }
        }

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
        float wetness = level.getRainLevel(partialTick);

        pipeline.captureFrameData(modelView, projection,
                camX, camY, camZ,
                sunAngle, worldTime,
                rainStrength, wetness);

        // Capture environment data for lighting uniforms
        mccs$captureEnvironment(pipeline, mc, camera, level, partialTick);

        // Compute shadow matrices for deferred/composite passes
        pipeline.computeShadowMatrices(celestialAngle);

        // Read center depth and update smoothed value
        pipeline.updateCenterDepthSmooth();

        // End level render phase
        pipeline.setInLevelRender(false);

        // === Execute full shader pipeline ===

        // Restore mainRenderTarget.frameBufferId to original
        int savedFboId = pipeline.getSavedMainFboId();
        if (savedFboId < 0) {
            mccs$LOGGER.warn("[MCCS] No saved FBO ID, skipping pipeline");
            return;
        }
        mainTarget.frameBufferId = savedFboId;
        pipeline.setSavedMainFboId(-1);

        // Drain any pre-existing GL errors
        while (GL11.glGetError() != 0) { /* drain */ }

        GL11.glDisable(GL11.GL_SCISSOR_TEST);

        int sceneWidth = fbManager.getSceneWidth();
        int sceneHeight = fbManager.getSceneHeight();

        // Execute the full pipeline: deferred → composite → final
        if (pipeline.hasCompositePipeline()) {
            pipeline.executeDeferredPasses(sceneWidth, sceneHeight);
            pipeline.executeCompositePasses(sceneWidth, sceneHeight);
            pipeline.executeFinalPass(mainTarget.width, mainTarget.height, savedFboId);
        } else {
            pipeline.executePassthroughFinal(mainTarget.width, mainTarget.height, savedFboId);
        }

        pipeline.endFrame();

        // Unbind pipeline textures to prevent feedback loop on next frame.
        for (int i = 4; i < 28; i++) {
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + i);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
        }
        GL13.glActiveTexture(GL13.GL_TEXTURE0);

        // === Resync GlStateManager cache ===
        // Unbind shader program via GL20 to sync state.
        GL20.glUseProgram(0);

        // Prepare mainRenderTarget for GUI rendering on top of pipeline output.
        GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, savedFboId);
        GL20.glDrawBuffers(new int[]{GL30.GL_COLOR_ATTACHMENT0});

        // Restore depth/blend/color state through RenderSystem to sync cache
        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(true);
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.colorMask(true, true, true, true);

        // Sync active texture unit via RenderSystem
        RenderSystem.activeTexture(GL13.GL_TEXTURE0);

        // Bind mainRenderTarget so MC's state tracking is consistent for GUI
        mainTarget.bindWrite(true);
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

    /**
     * Capture environment data from Minecraft's game state for shader uniforms.
     */
    @Unique
    private static void mccs$captureEnvironment(ShaderPipeline pipeline, Minecraft mc,
                                                 Camera camera, ClientLevel level, float partialTick) {
        BlockPos cameraBlockPos = camera.getBlockPosition();
        int blockLight = level.getBrightness(LightLayer.BLOCK, cameraBlockPos);
        int skyLight = level.getBrightness(LightLayer.SKY, cameraBlockPos);
        int eyeBrightnessX = blockLight * 16;
        int eyeBrightnessY = skyLight * 16;

        float screenBrightness = mc.options.gamma().get().floatValue();

        float[] fogColor = RenderSystem.getShaderFogColor();
        float fogR = fogColor[0];
        float fogG = fogColor[1];
        float fogB = fogColor[2];

        float fogStart = RenderSystem.getShaderFogStart();
        float fogEnd = RenderSystem.getShaderFogEnd();

        Vec3 skyColor = level.getSkyColor(camera.getPosition(), partialTick);
        float skyR = (float) skyColor.x;
        float skyG = (float) skyColor.y;
        float skyB = (float) skyColor.z;

        float nightVision = 0.0f;
        if (mc.player != null && mc.player.hasEffect(MobEffects.NIGHT_VISION)) {
            nightVision = 1.0f;
        }

        float near = 0.05f;
        float far = mc.options.renderDistance().get() * 16.0f;

        int isEyeInWater = 0;
        FogType fogType = camera.getFluidInCamera();
        if (fogType == FogType.WATER) {
            isEyeInWater = 1;
        } else if (fogType == FogType.LAVA) {
            isEyeInWater = 2;
        }

        int heldBlockLightValue = 0;
        int heldItemId = 0;
        if (mc.player != null) {
            net.minecraft.world.item.ItemStack heldStack = mc.player.getMainHandItem();
            if (!heldStack.isEmpty() && heldStack.getItem() instanceof net.minecraft.world.item.BlockItem blockItem) {
                heldBlockLightValue = blockItem.getBlock().defaultBlockState().getLightEmission();
            }
        }

        int moonPhase = level.getMoonPhase();
        float eyeAltitude = (float) camera.getPosition().y;
        int worldDay = (int)(level.getDayTime() / 24000L);

        pipeline.captureEnvironmentData(
                eyeBrightnessX, eyeBrightnessY,
                screenBrightness,
                fogR, fogG, fogB,
                fogStart, fogEnd,
                skyR, skyG, skyB,
                nightVision,
                near, far,
                isEyeInWater,
                heldItemId, heldBlockLightValue,
                moonPhase, eyeAltitude, worldDay);
    }
}
