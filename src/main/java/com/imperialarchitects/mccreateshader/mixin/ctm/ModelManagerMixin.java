package com.imperialarchitects.mccreateshader.mixin.ctm;

import com.imperialarchitects.mccreateshader.ctm.ConnectedTextureManager;
import com.imperialarchitects.mccreateshader.ctm.HdTextureLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.model.ModelManager;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.profiling.ProfilerFiller;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Hooks into ModelManager to trigger CTM and HD texture loading
 * after model reload completes. This ensures CTM definitions are
 * available when blocks start rendering.
 */
@Mixin(ModelManager.class)
public class ModelManagerMixin {

    /**
     * After models are applied (reload complete), load CTM definitions
     * and scan for HD textures.
     */
    @Inject(method = "apply", at = @At("RETURN"))
    private void mccs$onModelReloadComplete(@Coerce Object reloadState,
                                              ProfilerFiller profiler,
                                              CallbackInfo ci) {
        ResourceManager resourceManager = Minecraft.getInstance().getResourceManager();

        // Load HD texture info
        HdTextureLoader.getInstance().scanForHdTextures(resourceManager);

        // Load CTM definitions from resource packs
        ConnectedTextureManager.getInstance().loadFromResourcePacks(resourceManager);
    }
}
