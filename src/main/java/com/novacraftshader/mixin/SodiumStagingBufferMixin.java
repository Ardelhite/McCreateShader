package com.novacraftshader.mixin;

import com.novacraftshader.integration.SodiumTerrainMirror;
import net.caffeinemc.mods.sodium.client.gl.buffer.GlBuffer;
import net.caffeinemc.mods.sodium.client.gl.device.CommandList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.nio.ByteBuffer;

/**
 * Mirrors Sodium's mesh uploads into the region arenas.
 *
 * <p>{@code StagingBuffer.enqueueCopy} is the anchored funnel every chunk
 * mesh passes through on its way into a region's geometry buffer, with the
 * destination and offset in hand -- the arena-shaped equivalent of vanilla's
 * {@code VertexBuffer.upload}. Both implementations are patched; which one
 * runs depends on GL capabilities.
 */
@Mixin(targets = {
        "net.caffeinemc.mods.sodium.client.gl.arena.staging.MappedStagingBuffer",
        "net.caffeinemc.mods.sodium.client.gl.arena.staging.FallbackStagingBuffer"
}, remap = false)
public abstract class SodiumStagingBufferMixin {

    @Inject(method = "enqueueCopy", at = @At("HEAD"), remap = false)
    private void novacraftshader$mirrorUpload(CommandList commandList, ByteBuffer data,
                                              GlBuffer dst, long writeOffset,
                                              CallbackInfo ci) {
        SodiumTerrainMirror.captureUpload(dst.handle(), data, writeOffset);
    }
}
