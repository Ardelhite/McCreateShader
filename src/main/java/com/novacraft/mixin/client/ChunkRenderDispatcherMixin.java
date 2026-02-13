package com.novacraft.mixin.client;

import com.novacraft.client.render.terrain.ChunkRenderManager;
import com.mojang.logging.LogUtils;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.slf4j.Logger;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Hooks into SectionRenderDispatcher to profile chunk compilation.
 * Tracks compilation throughput and timing to measure optimization impact.
 *
 * NOTE: This mixin is currently disabled in the mixin config (1.21.1 migration).
 * Method targets need verification against 1.21.1 SectionRenderDispatcher API.
 */
@Mixin(SectionRenderDispatcher.class)
public class ChunkRenderDispatcherMixin {

    @Unique
    private static final Logger mccs$logger = LogUtils.getLogger();

    @Unique
    private static final AtomicInteger mccs$syncCompileCount = new AtomicInteger(0);

    @Unique
    private static final AtomicLong mccs$totalCompileNanos = new AtomicLong(0);

    @Unique
    private static long mccs$lastLogTime = 0;
}
