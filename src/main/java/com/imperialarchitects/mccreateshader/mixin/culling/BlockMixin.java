package com.imperialarchitects.mccreateshader.mixin.culling;

import com.imperialarchitects.mccreateshader.culling.LeafCuller;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Adds leaf block internal face culling.
 * When two leaf blocks are adjacent, the shared face is not rendered,
 * significantly reducing triangle count in forests.
 */
@Mixin(Block.class)
public class BlockMixin {

    @Inject(method = "shouldRenderFace", at = @At("HEAD"), cancellable = true)
    private static void mccs$cullLeafFaces(BlockState state, BlockGetter level, BlockPos pos,
                                            Direction face, BlockPos neighborPos,
                                            CallbackInfoReturnable<Boolean> cir) {
        if (LeafCuller.shouldCullFace(state, level, pos, face, neighborPos)) {
            cir.setReturnValue(false);
        }
    }
}
