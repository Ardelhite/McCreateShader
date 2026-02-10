package com.imperialarchitects.mccreateshader.mixin.memory;

import com.imperialarchitects.mccreateshader.optimization.memory.ModelDeduplicator;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.MultiPartBakedModel;
import net.minecraft.world.level.block.state.BlockState;
import org.apache.commons.lang3.tuple.Pair;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;
import java.util.function.Predicate;

/**
 * Deduplicates BakedModel instances within MultiPartBakedModel selectors.
 * When multiple selectors reference structurally identical models,
 * they are replaced with a shared reference to reduce memory usage.
 */
@Mixin(MultiPartBakedModel.class)
public class MultiPartBakedModelMixin {

    @Shadow
    @Final
    private List<Pair<Predicate<BlockState>, BakedModel>> selectors;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void mccs$deduplicateModels(List<Pair<Predicate<BlockState>, BakedModel>> pSelectors, CallbackInfo ci) {
        ModelDeduplicator.deduplicateSelectors(this.selectors);
    }
}
