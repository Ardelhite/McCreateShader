package com.imperialarchitects.mccreateshader.ctm;

import com.imperialarchitects.mccreateshader.config.MccsConfig;
import com.imperialarchitects.mccreateshader.ctm.methods.*;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.registries.ForgeRegistries;
import org.slf4j.Logger;

import java.io.InputStream;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Central manager for Connected Texture Mod (CTM) functionality.
 *
 * Loads OptiFine-compatible CTM property files from resource packs
 * and provides texture replacement at render time.
 *
 * Resource pack paths scanned:
 *   assets/<namespace>/optifine/ctm/... /*.properties
 *   assets/<namespace>/mcpatcher/ctm/... /*.properties
 */
public final class ConnectedTextureManager {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final ConnectedTextureManager INSTANCE = new ConnectedTextureManager();

    /** CTM method implementations keyed by method name. */
    private final Map<String, CtmMethod> methods = new HashMap<>();

    /** CTM definitions keyed by block registry name. */
    private final Map<ResourceLocation, List<CtmEntry>> blockEntries = new ConcurrentHashMap<>();

    /** CTM definitions keyed by tile name (for matchTiles). */
    private final Map<String, List<CtmEntry>> tileEntries = new ConcurrentHashMap<>();

    /** Cache of resolved tile sprites per CTM entry. */
    private final Map<CtmEntry, TextureAtlasSprite[]> spriteCache = new ConcurrentHashMap<>();

    private boolean loaded = false;

    private ConnectedTextureManager() {
        registerMethod(new FullCtmMethod());
        registerMethod(new HorizontalCtmMethod());
        registerMethod(new VerticalCtmMethod());
        registerMethod(new OverlayCtmMethod());
        registerMethod(new FixedCtmMethod());
        registerMethod(new RandomCtmMethod());
        registerMethod(new RepeatCtmMethod());
    }

    public static ConnectedTextureManager getInstance() {
        return INSTANCE;
    }

    private void registerMethod(CtmMethod method) {
        methods.put(method.getId(), method);
    }

    /**
     * Load all CTM definitions from the current resource packs.
     * Called on resource reload.
     */
    public void loadFromResourcePacks(ResourceManager resourceManager) {
        if (!MccsConfig.CTM.enableCtm.get()) return;

        clear();

        int loaded = 0;
        // Scan both OptiFine and MCPatcher paths
        for (String prefix : new String[]{"optifine/ctm", "mcpatcher/ctm"}) {
            loaded += scanCtmDirectory(resourceManager, "minecraft", prefix);
        }

        // Also scan mod namespaces
        for (String namespace : resourceManager.getNamespaces()) {
            if ("minecraft".equals(namespace)) continue;
            for (String prefix : new String[]{"optifine/ctm", "mcpatcher/ctm"}) {
                loaded += scanCtmDirectory(resourceManager, namespace, prefix);
            }
        }

        this.loaded = true;
        LOGGER.info("CTM: Loaded {} connected texture definitions", loaded);
    }

    /**
     * Scan a directory in resource packs for .properties files.
     */
    private int scanCtmDirectory(ResourceManager resourceManager, String namespace, String prefix) {
        int count = 0;
        String basePath = prefix;

        // Find all .properties files under this path
        Map<ResourceLocation, Resource> resources = resourceManager.listResources(
                basePath, path -> path.getPath().endsWith(".properties"));

        for (Map.Entry<ResourceLocation, Resource> entry : resources.entrySet()) {
            ResourceLocation location = entry.getKey();
            if (!location.getNamespace().equals(namespace)) continue;

            try (InputStream stream = entry.getValue().open()) {
                CtmProperties props = CtmProperties.parse(stream, location);
                if (props != null) {
                    registerCtmEntry(props, location);
                    count++;
                }
            } catch (Exception e) {
                LOGGER.warn("CTM: Failed to load properties file: {}", location, e);
            }
        }

        return count;
    }

    /**
     * Register a parsed CTM entry.
     */
    private void registerCtmEntry(CtmProperties props, ResourceLocation source) {
        CtmMethod method = methods.get(props.getMethod());
        if (method == null) {
            LOGGER.warn("CTM: Unknown method '{}' in {}", props.getMethod(), source);
            return;
        }

        // Skip overlay method if disabled in config
        if ("overlay".equals(props.getMethod()) && !MccsConfig.CTM.enableOverlayMethod.get()) {
            return;
        }

        CtmEntry entry = new CtmEntry(props, method, source);

        // Register by matchBlocks
        for (ResourceLocation blockId : props.getMatchBlocks()) {
            blockEntries.computeIfAbsent(blockId, k -> new ArrayList<>()).add(entry);
        }

        // Register by matchTiles
        for (String tileName : props.getMatchTiles()) {
            tileEntries.computeIfAbsent(tileName, k -> new ArrayList<>()).add(entry);
        }
    }

    /**
     * Get the replacement quad for a block face, applying CTM if applicable.
     *
     * @param world block access for neighbor queries
     * @param pos block position
     * @param state block state being rendered
     * @param face face direction (null for non-directional quads)
     * @param quad the original BakedQuad
     * @return the replacement quad (may be the same as original if no CTM applies)
     */
    public BakedQuad getCtmQuad(BlockGetter world, BlockPos pos, BlockState state,
                                 Direction face, BakedQuad quad) {
        if (!loaded || !MccsConfig.CTM.enableCtm.get()) return quad;
        if (world == null || face == null) return quad;

        ResourceLocation blockId = ForgeRegistries.BLOCKS.getKey(state.getBlock());
        if (blockId == null) return quad;

        // Look up CTM entries for this block
        List<CtmEntry> entries = blockEntries.get(blockId);
        if (entries == null || entries.isEmpty()) {
            // Try matchTiles lookup using the quad's sprite
            TextureAtlasSprite sprite = quad.getSprite();
            if (sprite != null) {
                String spriteName = sprite.contents().name().getPath();
                entries = tileEntries.get(spriteName);
            }
        }

        if (entries == null || entries.isEmpty()) return quad;

        // Try each entry (sorted by weight)
        for (CtmEntry entry : entries) {
            String faceName = face.getName().toLowerCase(Locale.ROOT);
            if (!entry.properties.appliesTo(faceName)) continue;

            TextureAtlasSprite[] tiles = resolveTileSprites(entry);
            if (tiles == null || tiles.length == 0) continue;

            int tileIndex = entry.method.getTileIndex(world, pos, state, face, tiles);
            if (tileIndex < 0 || tileIndex >= tiles.length) continue;

            TextureAtlasSprite replacementSprite = tiles[tileIndex];
            if (replacementSprite == null) continue;

            return CtmQuadTransformer.retexture(quad, quad.getSprite(), replacementSprite);
        }

        return quad;
    }

    /**
     * Resolve tile sprites for a CTM entry from the block texture atlas.
     */
    private TextureAtlasSprite[] resolveTileSprites(CtmEntry entry) {
        return spriteCache.computeIfAbsent(entry, e -> {
            TextureAtlas atlas = Minecraft.getInstance().getModelManager()
                    .getAtlas(InventoryMenu.BLOCK_ATLAS);
            List<ResourceLocation> tileLocs = e.properties.getTileLocations();
            TextureAtlasSprite[] sprites = new TextureAtlasSprite[tileLocs.size()];

            for (int i = 0; i < tileLocs.size(); i++) {
                sprites[i] = atlas.getSprite(tileLocs.get(i));
            }
            return sprites;
        });
    }

    /**
     * Check if CTM has any entries for a given block.
     */
    public boolean hasCtmForBlock(Block block) {
        ResourceLocation id = ForgeRegistries.BLOCKS.getKey(block);
        return id != null && blockEntries.containsKey(id);
    }

    /**
     * Clear all loaded CTM data. Called on resource reload.
     */
    public void clear() {
        blockEntries.clear();
        tileEntries.clear();
        spriteCache.clear();
        loaded = false;
    }

    public boolean isLoaded() { return loaded; }
    public int getDefinitionCount() { return blockEntries.values().stream().mapToInt(List::size).sum(); }

    /**
     * Internal CTM entry combining properties, method, and source location.
     */
    static final class CtmEntry {
        final CtmProperties properties;
        final CtmMethod method;
        final ResourceLocation source;

        CtmEntry(CtmProperties properties, CtmMethod method, ResourceLocation source) {
            this.properties = properties;
            this.method = method;
            this.source = source;
        }
    }
}
