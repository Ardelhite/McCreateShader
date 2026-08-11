package com.novacraftshader.mixin;

import com.novacraftshader.integration.SodiumTerrainMirror;
import net.caffeinemc.mods.sodium.client.gl.buffer.GlBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Follows Sodium's GPU-side buffer copies in the mirror.
 *
 * <p>Region arenas do not only receive uploads: when one fills, Sodium
 * allocates a replacement buffer and <em>compacts</em> the live segments into
 * it with {@code copyBufferSubData} -- new GL name, new offsets, and none of
 * it passing the staging seam. Without replaying those copies the mirror keys
 * go stale on the first resize and every draw afterwards misses. Mirroring
 * the copy primitive itself covers resize, compaction and any future use of
 * the same seam, because the mirror only acts when the source is a buffer it
 * already knows.
 */
@Mixin(targets = "net.caffeinemc.mods.sodium.client.gl.device.GLRenderDevice$ImmediateCommandList",
        remap = false)
public abstract class SodiumCommandListMixin {

    @Inject(method = "copyBufferSubData", at = @At("HEAD"), remap = false)
    private void novacraftshader$mirrorCopy(GlBuffer src, GlBuffer dst,
                                            long readOffset, long writeOffset,
                                            long bytes, CallbackInfo ci) {
        SodiumTerrainMirror.captureCopy(src.handle(), dst.handle(),
                readOffset, writeOffset, bytes);
    }
}
