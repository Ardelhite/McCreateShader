package com.imperialarchitects.mccreateshader.mixin.threading;

import com.imperialarchitects.mccreateshader.threading.MccsThreadPool;
import com.mojang.logging.LogUtils;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.world.level.chunk.ChunkStatus;
import org.slf4j.Logger;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Profiles chunk generation and loading performance in ChunkMap.
 * Tracks scheduling frequency, timing, and chunk lifecycle events
 * to feed data into the threading optimization infrastructure.
 */
@Mixin(ChunkMap.class)
public class ChunkMapMixin {

    @Unique
    private static final Logger mccs$logger = LogUtils.getLogger();

    @Unique
    private static final AtomicLong mccs$generationCount = new AtomicLong(0);

    @Unique
    private static final AtomicLong mccs$loadCount = new AtomicLong(0);

    @Unique
    private static final AtomicLong mccs$lastLogTime = new AtomicLong(0);

    /**
     * Track when chunk generation is scheduled.
     */
    @Inject(method = "scheduleChunkGeneration", at = @At("HEAD"))
    private void mccs$onScheduleChunkGeneration(ChunkHolder holder, ChunkStatus status,
                                                 CallbackInfoReturnable<CompletableFuture<?>> cir) {
        mccs$generationCount.incrementAndGet();
        mccs$periodicLog();
    }

    /**
     * Track when chunk unloading is processed.
     * Initialize thread pool lazily on first chunk operation.
     */
    @Inject(method = "processUnloads", at = @At("HEAD"))
    private void mccs$onProcessUnloads(CallbackInfo ci) {
        // Ensure thread pool is initialized when chunk system starts operating
        MccsThreadPool.getRenderPool();
    }

    @Unique
    private static void mccs$periodicLog() {
        long now = System.nanoTime();
        long last = mccs$lastLogTime.get();
        // Log every 30 seconds
        if (now - last > 30_000_000_000L && mccs$lastLogTime.compareAndSet(last, now)) {
            long gen = mccs$generationCount.get();
            long load = mccs$loadCount.get();
            if (gen > 0 || load > 0) {
                mccs$logger.debug("Chunk scheduling stats: generations={}, loads={}", gen, load);
            }
        }
    }
}
