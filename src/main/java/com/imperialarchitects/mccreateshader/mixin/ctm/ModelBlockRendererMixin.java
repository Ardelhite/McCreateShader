package com.imperialarchitects.mccreateshader.mixin.ctm;

import com.imperialarchitects.mccreateshader.ctm.ConnectedTextureManager;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import java.util.ArrayList;
import java.util.List;

/**
 * Hooks into ModelBlockRenderer to apply Connected Texture Method (CTM)
 * quad transformations before face rendering.
 *
 * Targets both AO and flat rendering paths to modify the quad list
 * before it is iterated for rendering.
 */
@Mixin(ModelBlockRenderer.class)
public class ModelBlockRendererMixin {

    /**
     * Modify the quad list in renderModelFaceAO to apply CTM.
     * Parameter 'quads' is the List<BakedQuad> parameter at index 5 (0-based).
     */
    @ModifyVariable(
            method = "renderModelFaceAO",
            at = @At("HEAD"),
            argsOnly = true,
            ordinal = 0
    )
    private List<BakedQuad> mccs$transformQuadsAO(List<BakedQuad> quads,
                                                    BlockAndTintGetter level,
                                                    BlockState state,
                                                    BlockPos pos) {
        return mccs$applyCtm(quads, level, state, pos);
    }

    /**
     * Modify the quad list in renderModelFaceFlat to apply CTM.
     */
    @ModifyVariable(
            method = "renderModelFaceFlat",
            at = @At("HEAD"),
            argsOnly = true,
            ordinal = 0
    )
    private List<BakedQuad> mccs$transformQuadsFlat(List<BakedQuad> quads,
                                                      BlockAndTintGetter level,
                                                      BlockState state,
                                                      BlockPos pos) {
        return mccs$applyCtm(quads, level, state, pos);
    }

    /**
     * Apply CTM transformations to a list of BakedQuads.
     */
    private static List<BakedQuad> mccs$applyCtm(List<BakedQuad> quads,
                                                    BlockAndTintGetter level,
                                                    BlockState state,
                                                    BlockPos pos) {
        ConnectedTextureManager ctm = ConnectedTextureManager.getInstance();
        if (!ctm.isLoaded() || quads.isEmpty()) return quads;

        boolean anyChanged = false;
        List<BakedQuad> result = null;

        for (int i = 0; i < quads.size(); i++) {
            BakedQuad original = quads.get(i);
            Direction face = original.getDirection();
            BakedQuad transformed = ctm.getCtmQuad(level, pos, state, face, original);

            if (transformed != original) {
                if (!anyChanged) {
                    // Lazily create a mutable copy
                    result = new ArrayList<>(quads);
                    anyChanged = true;
                }
                result.set(i, transformed);
            }
        }

        return anyChanged ? result : quads;
    }
}
