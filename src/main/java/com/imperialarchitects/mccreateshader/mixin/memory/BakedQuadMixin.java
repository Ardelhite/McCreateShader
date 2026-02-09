package com.imperialarchitects.mccreateshader.mixin.memory;

import com.imperialarchitects.mccreateshader.optimization.memory.QuadDeduplicator;
import net.minecraft.client.renderer.block.model.BakedQuad;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Interns BakedQuad vertex data arrays so identical quads share the same int[].
 * Each BakedQuad stores 32 ints (128 bytes) of vertex data. Many quads across
 * different block models have identical data and can share a single array.
 */
@Mixin(BakedQuad.class)
public class BakedQuadMixin {

    @Mutable
    @Shadow
    @Final
    protected int[] vertices;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void mccs$internVertices(CallbackInfo ci) {
        this.vertices = QuadDeduplicator.intern(this.vertices);
    }
}
