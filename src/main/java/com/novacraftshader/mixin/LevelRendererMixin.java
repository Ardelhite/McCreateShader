package com.novacraftshader.mixin;

import com.novacraftshader.graphics.RenderPath;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.RenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The seam where terrain drawing could move to Vulkan.
 *
 * <p>{@code renderSectionLayer} is called once per terrain pass per frame -- one
 * call for solid, one for cutout, one for translucent -- and each call draws
 * every visible chunk section of that pass. It is the narrowest place in
 * Minecraft's renderer where a whole class of geometry can be taken over at
 * once, which makes it the right first seam rather than something further in.
 *
 * <p>This mixin is applied only when
 * {@link com.novacraftshader.DevMode#isRenderInterceptionEnabled()} is on; see
 * {@link NovaCraftShaderMixinPlugin}. It holds no logic of its own so that
 * everything worth testing lives in {@link RenderPath}, which is reachable from
 * an ordinary test.
 */
@Mixin(LevelRenderer.class)
public abstract class LevelRendererMixin {

    /**
     * Note the pass, and let it be withheld from Minecraft's renderer.
     *
     * <p>Cancelling here skips the entire pass. Nothing draws in its place yet,
     * so a cancelled pass means that geometry is simply missing -- which is the
     * point: a pass that visibly disappears is a pass this mod has actually
     * taken, as opposed to one it has only injected next to.
     */
    @Inject(method = "renderSectionLayer", at = @At("HEAD"), cancellable = true)
    private void novacraftshader$beginSectionLayer(RenderType type, double x, double y,
                                                   double z, org.joml.Matrix4f modelView,
                                                   org.joml.Matrix4f projection,
                                                   CallbackInfo callback) {
        // Recorded before the suppression decision on purpose: the mirror must
        // see the pass whether or not GL is allowed to draw it, or suppressing
        // GL terrain would blind the Vulkan copy of the same pass.
        com.novacraftshader.integration.TerrainMirror.captureSolidPass(type, x, y, z,
                modelView, projection,
                ((LevelRendererAccessor) this).novacraftshader$visibleSections());
        if (RenderPath.beginSectionLayer(type)) {
            callback.cancel();
        }
    }
}
