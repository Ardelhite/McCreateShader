package com.novacraftshader.mixin;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Read access to the frustum-culled section list.
 *
 * <p>The terrain mirror records exactly the sections vanilla decided to draw,
 * which keeps vanilla's CPU culling as the correctness reference instead of
 * re-deriving visibility. An accessor changes no bytecode beyond adding the
 * getter, and it is gated with the rest of the window-mode mixins.
 */
@Mixin(LevelRenderer.class)
public interface LevelRendererAccessor {

    @Accessor("visibleSections")
    ObjectArrayList<SectionRenderDispatcher.RenderSection> novacraftshader$visibleSections();
}
