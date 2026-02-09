package com.imperialarchitects.mccreateshader.mixin.culling;

import net.minecraft.client.particle.Particle;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Accessor for Particle's protected position fields.
 */
@Mixin(Particle.class)
public interface ParticleAccessor {

    @Accessor("x")
    double mccs$getX();

    @Accessor("y")
    double mccs$getY();

    @Accessor("z")
    double mccs$getZ();
}
