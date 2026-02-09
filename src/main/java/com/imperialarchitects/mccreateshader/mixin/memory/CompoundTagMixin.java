package com.imperialarchitects.mccreateshader.mixin.memory;

import com.imperialarchitects.mccreateshader.optimization.memory.LazyNbtInitializer;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.util.HashMap;

/**
 * Optimizes CompoundTag memory by replacing the default HashMap with an
 * optimized version that uses a smaller initial capacity and interns
 * string keys to reduce duplicate String allocations.
 */
@Mixin(CompoundTag.class)
public class CompoundTagMixin {

    /**
     * Replace Maps.newHashMap() in the no-arg constructor with an optimized HashMap
     * that uses smaller initial capacity and interns string keys.
     */
    @Redirect(
            method = "<init>()V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/google/common/collect/Maps;newHashMap()Ljava/util/HashMap;"
            )
    )
    private static HashMap<String, Tag> mccs$createOptimizedMap() {
        return LazyNbtInitializer.createOptimizedMap();
    }
}
