package com.novacraft.client.texture.highres;

import com.novacraft.forge.ForgeConfigBridge;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.slf4j.Logger;

import java.io.InputStream;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Loads HD textures (higher than 16x16) from resource packs.
 *
 * HD textures are detected automatically when resource packs contain
 * textures with resolution higher than 16x16. The loader tracks which
 * textures are HD and provides resolution information for mipmap
 * generation and atlas allocation.
 *
 * Also supports CTM tile textures that need to be registered with
 * the texture atlas for stitching.
 */
public final class HdTextureLoader {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final HdTextureLoader INSTANCE = new HdTextureLoader();

    /** Set of ResourceLocations that are HD textures (>16x16). */
    private final Set<ResourceLocation> hdTextures = new HashSet<>();

    /** Maximum detected texture resolution across all loaded textures. */
    private int maxDetectedResolution = 16;

    /** Number of HD textures detected. */
    private int hdTextureCount = 0;

    private HdTextureLoader() {}

    public static HdTextureLoader getInstance() {
        return INSTANCE;
    }

    /**
     * Scan resource packs for HD textures and CTM tile textures.
     * Called during resource reload before atlas stitching.
     *
     * @param resourceManager the resource manager
     */
    public void scanForHdTextures(ResourceManager resourceManager) {
        if (!ForgeConfigBridge.CTM.enableHdTextures.get()) return;

        clear();

        int maxRes = ForgeConfigBridge.CTM.maxTextureResolution.get();

        // Scan block textures
        scanNamespace(resourceManager, "textures/block", maxRes);

        // Scan entity textures
        scanNamespace(resourceManager, "textures/entity", maxRes);

        if (hdTextureCount > 0) {
            LOGGER.info("HD Textures: Detected {} HD textures (max resolution: {}x{})",
                    hdTextureCount, maxDetectedResolution, maxDetectedResolution);
        }
    }

    /**
     * Scan a texture directory for HD textures.
     */
    private void scanNamespace(ResourceManager resourceManager, String path, int maxRes) {
        Map<ResourceLocation, Resource> textures = resourceManager.listResources(
                path, loc -> loc.getPath().endsWith(".png"));

        for (Map.Entry<ResourceLocation, Resource> entry : textures.entrySet()) {
            ResourceLocation location = entry.getKey();

            try (InputStream stream = entry.getValue().open()) {
                NativeImage image = NativeImage.read(stream);
                int width = image.getWidth();
                int height = image.getHeight();
                image.close();

                if (width > 16 && width <= maxRes) {
                    hdTextures.add(location);
                    hdTextureCount++;

                    if (width > maxDetectedResolution) {
                        maxDetectedResolution = width;
                    }
                }
            } catch (Exception e) {
                // Non-critical: many textures may not be simple PNGs
            }
        }
    }

    /**
     * Collect CTM tile texture locations that need to be added to the atlas.
     * These are textures referenced by CTM .properties files that may not
     * otherwise be loaded by vanilla's atlas stitcher.
     *
     * @param resourceManager the resource manager
     * @return set of additional texture locations to add to the block atlas
     */
    public Set<ResourceLocation> collectCtmTileTextures(ResourceManager resourceManager) {
        Set<ResourceLocation> additionalTextures = new HashSet<>();

        if (!ForgeConfigBridge.CTM.enableCtm.get()) return additionalTextures;

        // Scan OptiFine/MCPatcher CTM directories for tile textures
        for (String prefix : new String[]{"optifine/ctm", "mcpatcher/ctm"}) {
            Map<ResourceLocation, Resource> pngFiles = resourceManager.listResources(
                    prefix, loc -> loc.getPath().endsWith(".png"));

            for (ResourceLocation loc : pngFiles.keySet()) {
                // Convert resource path to texture atlas path
                // e.g., "optifine/ctm/glass/0.png" → "optifine/ctm/glass/0"
                String path = loc.getPath();
                if (path.endsWith(".png")) {
                    path = path.substring(0, path.length() - 4);
                }
                additionalTextures.add(ResourceLocation.fromNamespaceAndPath(loc.getNamespace(), path));
            }
        }

        if (!additionalTextures.isEmpty()) {
            LOGGER.info("HD Textures: Registered {} CTM tile textures for atlas stitching",
                    additionalTextures.size());
        }

        return additionalTextures;
    }

    /**
     * Calculate the optimal mipmap level for the current texture set.
     * Higher resolution textures benefit from more mipmap levels.
     *
     * @return optimal mipmap levels (0 = no mipmaps)
     */
    public int getOptimalMipmapLevels() {
        if (!ForgeConfigBridge.CTM.generateMipmaps.get()) return 0;

        // log2(maxRes) - log2(16) additional mipmap levels
        int baseLevels = 4; // vanilla default
        int extraLevels = 0;
        int res = maxDetectedResolution;
        while (res > 16) {
            extraLevels++;
            res >>= 1;
        }

        return baseLevels + extraLevels;
    }

    /**
     * Check if a texture is HD (higher than 16x16).
     */
    public boolean isHdTexture(ResourceLocation location) {
        return hdTextures.contains(location);
    }

    public void clear() {
        hdTextures.clear();
        maxDetectedResolution = 16;
        hdTextureCount = 0;
    }

    // Statistics
    public int getHdTextureCount() { return hdTextureCount; }
    public int getMaxDetectedResolution() { return maxDetectedResolution; }
}
