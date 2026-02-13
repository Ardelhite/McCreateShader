package com.novacraft.mixin.client;

import com.novacraft.client.shader.pipeline.ShaderBridge;
import com.mojang.blaze3d.vertex.VertexBuffer;
import net.minecraft.client.renderer.ShaderInstance;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Intercepts VertexBuffer drawing to replace MC's shader programs
 * with our gbuffers programs at the correct point in the draw pipeline.
 *
 * In MC 1.20.1, drawWithShader() delegates to _drawWithShader() which
 * contains the actual GL calls. The caller binds the VAO before calling
 * drawWithShader(), so by the time _drawWithShader runs, GL state is ready.
 *
 * MC's _drawWithShader() flow (bytecode verified):
 *   1. Set up samplers and uniforms
 *   2. shader.apply()                ← MC's program bound
 *   3. ★ Our inject: swap to gbuffers program (VAO already bound by caller)
 *   4. this.draw()                   ← RenderSystem.drawElements()
 *   5. ★ Our inject: restore MC's program
 *   6. shader.clear()                ← MC clears its shader
 *
 * Note: bind() and setupBufferState() happen during upload, not during draw.
 * The VAO is bound by the caller (e.g., LevelRenderer) before drawWithShader().
 *
 * Terrain rendering:
 *   Terrain uses a different path: renderChunkLayer() applies the shader ONCE,
 *   then loops over chunks calling VertexBuffer.draw() (no-arg, bare glDrawElements).
 *   LevelRendererTerrainMixin sets a terrain-active flag, and this mixin intercepts
 *   draw() to swap our gbuffers program per-chunk with the correct chunk offset
 *   baked into the modelView matrix.
 */
@Mixin(VertexBuffer.class)
public class VertexBufferMixin {

    /**
     * Capture per-draw matrices before the draw pipeline begins.
     * These matrices include per-chunk translation that RenderSystem matrices lack.
     */
    @Inject(method = "drawWithShader", at = @At("HEAD"))
    private void mccs$captureDrawMatrices(Matrix4f modelView, Matrix4f projection,
                                           ShaderInstance shader, CallbackInfo ci) {
        ShaderBridge.getInstance().setPendingDrawMatrices(modelView, projection);
    }

    /**
     * After shader.apply(), swap MC's program with our gbuffers program.
     * At this point: VAO is bound (by caller), MC's program is active.
     * We replace it with our gbuffers program before draw() executes.
     */
    @Inject(method = "_drawWithShader",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/ShaderInstance;apply()V",
                    shift = At.Shift.AFTER))
    private void mccs$swapProgramBeforeDraw(Matrix4f modelView, Matrix4f projection,
                                             ShaderInstance shader, CallbackInfo ci) {
        ShaderBridge.getInstance().trySwapBeforeDraw(shader.getName());
    }

    /**
     * Before MC clears its shader, restore MC's program if we swapped it.
     * The draw has already completed with our gbuffers program at this point.
     */
    @Inject(method = "_drawWithShader",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/ShaderInstance;clear()V"))
    private void mccs$restoreProgramAfterDraw(Matrix4f modelView, Matrix4f projection,
                                               ShaderInstance shader, CallbackInfo ci) {
        ShaderBridge.getInstance().tryRestoreAfterDraw();
    }

    // --- Terrain rendering (via renderChunkLayer → draw()) ---

    /**
     * Before the bare draw() call, swap to our gbuffers program if terrain is active.
     * This handles terrain chunks that go through renderChunkLayer → VertexBuffer.draw()
     * instead of drawWithShader(). The per-chunk modelView matrix is computed by baking
     * MC's CHUNK_OFFSET into the base camera view matrix.
     *
     * Guard: only triggers when terrain flag is set AND no entity gbuffers swap is active
     * (since _drawWithShader also calls draw() internally).
     */
    @Inject(method = "draw", at = @At("HEAD"))
    private void mccs$beforeTerrainDraw(CallbackInfo ci) {
        ShaderBridge bridge = ShaderBridge.getInstance();
        if (bridge.isTerrainActive() && !bridge.isGbuffersActive()) {
            bridge.swapForTerrainDraw();
        }
    }

    /**
     * After the bare draw() call, restore MC's program if we swapped for terrain.
     * MC needs its program back for the next chunk's CHUNK_OFFSET upload.
     */
    @Inject(method = "draw", at = @At("RETURN"))
    private void mccs$afterTerrainDraw(CallbackInfo ci) {
        ShaderBridge.getInstance().restoreAfterTerrainDraw();
    }
}
