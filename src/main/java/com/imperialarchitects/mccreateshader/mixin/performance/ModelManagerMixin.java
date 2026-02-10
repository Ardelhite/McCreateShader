package com.imperialarchitects.mccreateshader.mixin.performance;

import com.imperialarchitects.mccreateshader.optimization.loading.DynamicModelLoader;
import net.minecraft.client.renderer.block.BlockModelShaper;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.registries.ForgeRegistries;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Profiles block model access patterns via BlockModelShaper.
 * Tracks which block models are actually accessed at runtime to identify
 * optimization opportunities for future lazy model loading.
 */
@Mixin(BlockModelShaper.class)
public class ModelManagerMixin {

    @Unique
    private static long mccs$accessCount = 0;

    @Inject(method = "getBlockModel", at = @At("HEAD"))
    private void mccs$trackBlockModelAccess(BlockState state,
                                             CallbackInfoReturnable<BakedModel> cir) {
        // Sample every 1000th access to reduce overhead
        if (++mccs$accessCount % 1000 == 0) {
            DynamicModelLoader.recordModelAccess(ForgeRegistries.BLOCKS.getKey(state.getBlock()));
        }
    }
}
