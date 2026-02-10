package com.imperialarchitects.mccreateshader.mixin.ctm;

import com.imperialarchitects.mccreateshader.ctm.HdTextureLoader;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.SpriteLoader;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.InventoryMenu;
import org.slf4j.Logger;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Set;

/**
 * Hooks into TextureAtlas to support CTM tile textures and HD textures.
 * Logs when block atlas is loaded with CTM tile information.
 */
@Mixin(TextureAtlas.class)
public class TextureAtlasMixin {

    @Unique
    private static final Logger mccs$LOGGER = LogUtils.getLogger();

    @Shadow
    @Final
    private ResourceLocation location;

    /**
     * After the block atlas is uploaded, log CTM tile texture info.
     */
    @Inject(method = "upload", at = @At("RETURN"))
    private void mccs$onAtlasUpload(SpriteLoader.Preparations preparations, CallbackInfo ci) {
        // Only process block atlas
        if (!InventoryMenu.BLOCK_ATLAS.equals(this.location)) return;

        // Collect CTM tile texture info for stats
        Set<ResourceLocation> ctmTiles = HdTextureLoader.getInstance()
                .collectCtmTileTextures(Minecraft.getInstance().getResourceManager());

        if (!ctmTiles.isEmpty()) {
            mccs$LOGGER.debug("CTM: {} tile textures referenced for block atlas", ctmTiles.size());
        }
    }
}
