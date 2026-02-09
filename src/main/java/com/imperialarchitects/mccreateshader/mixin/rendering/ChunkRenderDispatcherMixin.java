package com.imperialarchitects.mccreateshader.mixin.rendering;

import com.imperialarchitects.mccreateshader.rendering.chunk.ChunkRenderManager;
import com.mojang.logging.LogUtils;
import net.minecraft.client.renderer.chunk.ChunkRenderDispatcher;
import net.minecraft.client.renderer.chunk.RenderRegionCache;
import org.slf4j.Logger;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Hooks into ChunkRenderDispatcher to profile chunk compilation.
 * Tracks compilation throughput and timing to measure optimization impact.
 */
@Mixin(ChunkRenderDispatcher.class)
public class ChunkRenderDispatcherMixin {

    @Unique
    private static final Logger mccs$logger = LogUtils.getLogger();

    @Unique
    private static final AtomicInteger mccs$syncCompileCount = new AtomicInteger(0);

    @Unique
    private static final AtomicLong mccs$totalCompileNanos = new AtomicLong(0);

    @Unique
    private static long mccs$lastLogTime = 0;

    /**
     * Profile synchronous chunk rebuild.
     */
    @Inject(method = "rebuildChunkSync", at = @At("HEAD"))
    private void mccs$onRebuildChunkSyncStart(ChunkRenderDispatcher.RenderChunk renderChunk,
                                               RenderRegionCache regionCache,
                                               CallbackInfo ci) {
        mccs$syncCompileCount.incrementAndGet();
    }

    /**
     * Periodically log compilation stats.
     * Hook into rebuildChunkSync RETURN to measure timing.
     */
    @Inject(method = "rebuildChunkSync", at = @At("RETURN"))
    private void mccs$onRebuildChunkSyncEnd(ChunkRenderDispatcher.RenderChunk renderChunk,
                                             RenderRegionCache regionCache,
                                             CallbackInfo ci) {
        long now = System.nanoTime();
        if (now - mccs$lastLogTime > 60_000_000_000L) {
            mccs$lastLogTime = now;
            int count = mccs$syncCompileCount.getAndSet(0);
            if (count > 0) {
                ChunkRenderManager mgr = ChunkRenderManager.getInstance();
                mccs$logger.debug("Chunk compilation: syncRebuilds={}, totalSections={}, regions={}",
                        count, mgr.getTotalSections(), mgr.getTotalRegions());
            }
        }
    }
}
