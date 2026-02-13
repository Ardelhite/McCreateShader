package com.novacraft.mixin.client;

import com.novacraft.client.shader.pack.ShaderPackManager;
import com.novacraft.client.shader.framebuffer.FramebufferManager;
import com.novacraft.client.shader.pipeline.ShaderBridge;
import com.novacraft.client.shader.pipeline.ShaderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Camera;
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
import com.mojang.blaze3d.shaders.ProgramManager;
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
    private void mccs$onRenderLevelStart(float partialTick, long nanoTime,
                                          PoseStack poseStack, CallbackInfo ci) {
        ShaderPackManager manager = ShaderPackManager.getInstance();

        // Process deferred shader load/unload BEFORE any FBO swap.
        // This ensures FBO destruction doesn't invalidate a mid-frame mainRenderTarget swap.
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
        // Complementary Shaders uses colortex6 for normals and colortex7 for markers.
        // Uncovered pixels (sky, etc.) must have known default values or deferred
        // lighting passes will read garbage normals → incorrect lighting.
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
        // Normal encoding: normal.xyz * 0.5 + 0.5, so (0.5, 0.5, 1.0) = normal(0, 0, 1).
        // Prevents deferred pass from computing lighting with zero/garbage normals.
        GL30.glClearBufferfv(GL11.GL_COLOR, 1, new float[]{0.5f, 0.5f, 1.0f, 1.0f});
        GL30.glClearBufferfv(GL11.GL_COLOR, 6, new float[]{0.5f, 0.5f, 1.0f, 1.0f});

        // Reset to single draw buffer so non-intercepted MC rendering
        // (which has one fragment output) doesn't write undefined values to colortex1-7.
        // ShaderBridge will set proper DRAWBUFFERS when gbuffers programs bind.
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
     *
     * In MC 1.20.1, renderLevel() applies bobHurt/bobView to PoseStack BEFORE
     * camera rotation. By cancelling these calls, the PoseStack stays identity,
     * and camera rotation (mulPose XRot, YRot) gives a clean camera matrix.
     *
     * This is critical for depth buffer consistency: ALL rendering (sky, terrain,
     * entities) must use the same camera transform. Composite passes reconstruct
     * world positions via gbufferModelViewInverse (inverse of clean camera).
     * If the depth buffer was written with bobbed camera, the reconstructed
     * positions shift with walking → shadow/lighting oscillation.
     *
     * Iris handles this the same way: bobbing is removed from the PoseStack
     * during shader rendering (MixinModelViewBobbing).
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

        // Capture clean camera rotation from Camera angles.
        // After this redirect returns (with bobHurt skipped), MC applies:
        //   mulPose(XRot) → mulPose(YRot+180)
        // giving PoseStack = Rx * Ry = clean camera (no bobbing).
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
        // bobHurt is NOT called — PoseStack stays unmodified (identity)
    }

    /**
     * Cancel view bobbing (bobView) when shaders are active.
     * See mccs$redirectBobHurt for rationale.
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
     *
     * Iris-style: pipeline runs here (before GUI and blitToScreen), not after blitToScreen.
     */
    @Inject(method = "renderLevel", at = @At("RETURN"))
    private void mccs$onRenderLevelEnd(float partialTick, long nanoTime,
                                        PoseStack poseStack, CallbackInfo ci) {
        ShaderPackManager manager = ShaderPackManager.getInstance();
        if (!manager.isShadersActive()) return;

        ShaderPipeline pipeline = manager.getActivePipeline();
        FramebufferManager fbManager = manager.getFramebufferManager();
        Minecraft mc = Minecraft.getInstance();
        RenderTarget mainTarget = mc.getMainRenderTarget();
        int frame = pipeline.getFrameCounter();

        Camera camera = mc.gameRenderer.getMainCamera();
        ClientLevel level = mc.level;

        if (level == null) return;

        // Capture modelView and projection matrices.
        // Use the CLEAN (non-bobbed) camera matrix captured before bobHurt/bobView.
        // In Iris, gbufferModelView for composite passes uses the camera rotation
        // WITHOUT view bobbing. This prevents sunPosition and lighting from
        // oscillating with walking motion.
        // Fall back to the bobbed matrix from setTerrainActive() if clean not available.
        float[] modelView;
        float[] projection;
        ShaderBridge bridge = ShaderBridge.getInstance();
        float[] cleanMV = bridge.getCleanCameraView();
        float[] bridgeMV = bridge.getFrameCameraView();
        float[] bridgeProj = bridge.getFrameCameraProjection();
        if (cleanMV != null) {
            modelView = new float[16];
            System.arraycopy(cleanMV, 0, modelView, 0, 16);
            // Projection doesn't include bobbing — use bridge's or RenderSystem's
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
        float wetness = level.getRainLevel(partialTick); // wetness accumulates but we approximate

        pipeline.captureFrameData(modelView, projection,
                camX, camY, camZ,
                sunAngle, worldTime,
                rainStrength, wetness);

        // Capture environment data for lighting uniforms
        mccs$captureEnvironment(pipeline, mc, camera, level, partialTick);

        // Compute shadow matrices for deferred/composite passes
        pipeline.computeShadowMatrices(celestialAngle);

        // Read center depth and update smoothed value (for auto-exposure, DoF, etc.)
        pipeline.updateCenterDepthSmooth();

        // End level render phase — gbuffers interception no longer active
        pipeline.setInLevelRender(false);

        // === Execute full shader pipeline (Iris-style: before GUI, before blitToScreen) ===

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
        // Our pipeline used direct GL calls (GL11/GL20/GL30) that bypass GlStateManager's
        // internal cache. MC's blitToScreen and GUI rendering rely on this cache being
        // accurate — e.g., GlStateManager._glUseProgram() skips the GL call if the cache
        // says the program is already bound. If our pipeline left GL state out of sync
        // with the cache, MC's subsequent rendering (GUI + blitToScreen) may silently fail.
        //
        // Fix: use GlStateManager/RenderSystem API to restore state, which updates both
        // the actual GL state AND the cache.

        // Unbind shader program via GlStateManager to sync activeProgram cache.
        // Without this, blitToScreen's ShaderInstance.apply() may see cache==blitProgramId
        // and skip the glUseProgram call, leaving program 0 active → blit produces nothing.
        ProgramManager.glUseProgram(0);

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
     * Reads light levels, fog, sky color, gamma, night vision, etc.
     */
    @Unique
    private static void mccs$captureEnvironment(ShaderPipeline pipeline, Minecraft mc,
                                                 Camera camera, ClientLevel level, float partialTick) {
        // Eye brightness: block light + sky light at camera position (0-240 scale)
        BlockPos cameraBlockPos = camera.getBlockPosition();
        int blockLight = level.getBrightness(LightLayer.BLOCK, cameraBlockPos);
        int skyLight = level.getBrightness(LightLayer.SKY, cameraBlockPos);
        // Iris/OptiFine scale: raw light level (0-15) * 16 → 0-240
        int eyeBrightnessX = blockLight * 16;
        int eyeBrightnessY = skyLight * 16;

        // Screen brightness: Options.gamma (0.0 = Moody, 1.0 = Bright)
        float screenBrightness = mc.options.gamma().get().floatValue();

        // Fog color from RenderSystem (set by FogRenderer.setupColor during rendering)
        float[] fogColor = RenderSystem.getShaderFogColor();
        float fogR = fogColor[0];
        float fogG = fogColor[1];
        float fogB = fogColor[2];

        // Fog distances from RenderSystem
        float fogStart = RenderSystem.getShaderFogStart();
        float fogEnd = RenderSystem.getShaderFogEnd();

        // Sky color from ClientLevel
        Vec3 skyColor = level.getSkyColor(camera.getPosition(), partialTick);
        float skyR = (float) skyColor.x;
        float skyG = (float) skyColor.y;
        float skyB = (float) skyColor.z;

        // Night vision effect
        float nightVision = 0.0f;
        if (mc.player != null && mc.player.hasEffect(MobEffects.NIGHT_VISION)) {
            nightVision = 1.0f;
        }

        // Near/far clip planes
        // MC uses 0.05 near clip, far = render distance * 16 (chunks to blocks)
        float near = 0.05f;
        float far = mc.options.renderDistance().get() * 16.0f;

        // Is eye in water? 0=air, 1=water, 2=lava
        int isEyeInWater = 0;
        FogType fogType = camera.getFluidInCamera();
        if (fogType == FogType.WATER) {
            isEyeInWater = 1;
        } else if (fogType == FogType.LAVA) {
            isEyeInWater = 2;
        }

        // Held item light value
        int heldBlockLightValue = 0;
        int heldItemId = 0;
        if (mc.player != null) {
            // Get light emission from held item's block form
            net.minecraft.world.item.ItemStack heldStack = mc.player.getMainHandItem();
            if (!heldStack.isEmpty() && heldStack.getItem() instanceof net.minecraft.world.item.BlockItem blockItem) {
                heldBlockLightValue = blockItem.getBlock().defaultBlockState().getLightEmission();
            }
        }

        // Moon phase (0-7)
        int moonPhase = level.getMoonPhase();

        // Eye altitude: camera Y position in world coordinates
        float eyeAltitude = (float) camera.getPosition().y;

        // World day count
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
