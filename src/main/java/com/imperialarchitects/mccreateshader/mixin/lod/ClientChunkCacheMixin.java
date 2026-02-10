package com.imperialarchitects.mccreateshader.mixin.lod;

import com.imperialarchitects.mccreateshader.config.MccsConfig;
import com.imperialarchitects.mccreateshader.lod.LodManager;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.function.Consumer;

/**
 * Hooks into ClientChunkCache to capture chunk load/unload events
 * for LOD data extraction and lifecycle management.
 */
@Mixin(ClientChunkCache.class)
public class ClientChunkCacheMixin {

    @Shadow
    @Final
    ClientLevel level;

    /**
     * When a chunk is loaded from network data, extract LOD data.
     * Also auto-initializes the LOD system on first chunk for this dimension.
     */
    @Inject(method = "replaceWithPacketData", at = @At("RETURN"))
    private void mccs$onChunkLoaded(int chunkX, int chunkZ,
                                     FriendlyByteBuf buffer, CompoundTag tag,
                                     Consumer<?> consumer,
                                     CallbackInfoReturnable<LevelChunk> cir) {
        LevelChunk chunk = cir.getReturnValue();
        if (chunk != null) {
            LodManager manager = LodManager.getInstance();
            // Auto-initialize LOD when the first chunk arrives for a dimension
            if (!manager.isInitialized() && MccsConfig.LOD.enableLod.get()) {
                manager.initialize(level.dimension());
            }
            manager.onChunkLoaded(chunk, level);
        }
    }

    /**
     * When a chunk is unloaded, notify LOD system.
     */
    @Inject(method = "drop", at = @At("HEAD"))
    private void mccs$onChunkUnloaded(int chunkX, int chunkZ, CallbackInfo ci) {
        LodManager.getInstance().onChunkUnloaded(chunkX, chunkZ);
    }
}
