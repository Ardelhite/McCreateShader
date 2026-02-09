package com.imperialarchitects.mccreateshader.mixin.threading;

import com.mojang.logging.LogUtils;
import net.minecraft.server.level.ServerChunkCache;
import org.slf4j.Logger;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Profiles chunk tick performance in ServerChunkCache.
 * Tracks how long each chunk tick cycle takes to identify bottlenecks
 * and validate threading optimization improvements.
 */
@Mixin(ServerChunkCache.class)
public class ServerChunkCacheMixin {

    @Unique
    private static final Logger mccs$logger = LogUtils.getLogger();

    @Unique
    private static long mccs$tickStartNanos;

    @Unique
    private static final AtomicLong mccs$totalTickNanos = new AtomicLong(0);

    @Unique
    private static final AtomicLong mccs$tickCount = new AtomicLong(0);

    @Unique
    private static long mccs$maxTickNanos = 0;

    @Unique
    private static final AtomicLong mccs$lastLogTime = new AtomicLong(0);

    @Inject(method = "tickChunks", at = @At("HEAD"))
    private void mccs$onTickChunksStart(CallbackInfo ci) {
        mccs$tickStartNanos = System.nanoTime();
    }

    @Inject(method = "tickChunks", at = @At("RETURN"))
    private void mccs$onTickChunksEnd(CallbackInfo ci) {
        long elapsed = System.nanoTime() - mccs$tickStartNanos;
        mccs$totalTickNanos.addAndGet(elapsed);
        mccs$tickCount.incrementAndGet();

        if (elapsed > mccs$maxTickNanos) {
            mccs$maxTickNanos = elapsed;
        }

        // Log every 60 seconds
        long now = System.nanoTime();
        long last = mccs$lastLogTime.get();
        if (now - last > 60_000_000_000L && mccs$lastLogTime.compareAndSet(last, now)) {
            long count = mccs$tickCount.get();
            if (count > 0) {
                long totalNanos = mccs$totalTickNanos.get();
                double avgMs = (totalNanos / (double) count) / 1_000_000.0;
                double maxMs = mccs$maxTickNanos / 1_000_000.0;
                mccs$logger.debug("Chunk tick stats: count={}, avg={}ms, max={}ms",
                        count, String.format("%.2f", avgMs), String.format("%.2f", maxMs));

                // Reset for next period
                mccs$totalTickNanos.set(0);
                mccs$tickCount.set(0);
                mccs$maxTickNanos = 0;
            }
        }
    }
}
