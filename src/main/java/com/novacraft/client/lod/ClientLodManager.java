package com.novacraft.client.lod;

import com.novacraft.core.config.LodConfig;
import com.novacraft.core.lod.LodChunkData;
import com.novacraft.core.lod.LodDatabase;
import com.novacraft.forge.ForgeConfigBridge;
import com.novacraft.core.util.ChunkIOExecutor;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import org.slf4j.Logger;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Central manager for the LOD (Level of Detail) system.
 * Coordinates LOD data extraction, persistence, and rendering.
 *
 * Workflow:
 * 1. When a chunk is loaded, extract LOD data (height/color/biome)
 * 2. Store in memory and persist to SQLite database
 * 3. When rendering, render LOD chunks beyond vanilla render distance
 * 4. When a chunk is unloaded, LOD data is retained for distant rendering
 */
public final class ClientLodManager {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String LOD_DIR = "mccs-lod";

    private static final ClientLodManager INSTANCE = new ClientLodManager();

    /** In-memory LOD chunks, keyed by packed (chunkX, chunkZ). */
    private final ConcurrentHashMap<Long, LodChunkData> lodChunks = new ConcurrentHashMap<>();

    /** Database for persistent storage. */
    private LodDatabase database;

    /** Renderer for LOD chunks. */
    private final ClientLodRenderer renderer = new ClientLodRenderer();

    /** Current dimension key. */
    private String currentDimension = "";

    private boolean initialized = false;

    private ClientLodManager() {}

    public static ClientLodManager getInstance() {
        return INSTANCE;
    }

    /**
     * Initialize the LOD system for a dimension.
     */
    public void initialize(ResourceKey<Level> dimension) {
        if (!ForgeConfigBridge.LOD.enableLod.get()) return;

        String dimKey = dimension.location().toString();
        if (dimKey.equals(currentDimension) && initialized) return;

        shutdown();
        currentDimension = dimKey;

        // Open database
        if (ForgeConfigBridge.LOD.enableLodDatabase.get()) {
            Path lodDir = Minecraft.getInstance().gameDirectory.toPath().resolve(LOD_DIR);
            database = new LodDatabase(lodDir, dimKey);
            database.open();

            // Load existing data from database
            loadFromDatabase();
        }

        // Initialize renderer on render thread
        renderer.initialize();

        initialized = true;
        LOGGER.info("LOD system initialized for dimension '{}': {} chunks in database",
                dimKey, database != null ? database.getChunkCount() : 0);
    }

    /**
     * Called when a chunk is loaded from the network.
     * Extracts LOD data and stores it.
     */
    public void onChunkLoaded(LevelChunk chunk, Level level) {
        if (!initialized) return;

        LodConfig.LodDetail detail = ForgeConfigBridge.LOD.lodDetail.get();
        LodChunkData data = LodMeshGenerator.extractFromChunk(chunk, level, detail);

        long key = packKey(chunk.getPos().x, chunk.getPos().z);
        lodChunks.put(key, data);

        // Persist asynchronously
        if (database != null && database.isOpen()) {
            ChunkIOExecutor.submitSave(() -> database.saveChunk(data));
        }
    }

    /**
     * Called when a chunk is unloaded.
     * LOD data is retained in memory for distant rendering.
     */
    public void onChunkUnloaded(int chunkX, int chunkZ) {
        // Intentionally keep LOD data — that's the whole point
    }

    /**
     * Get all LOD chunks that should be rendered (beyond vanilla render distance).
     *
     * @param camChunkX camera chunk X
     * @param camChunkZ camera chunk Z
     * @param vanillaRenderDist vanilla render distance in chunks
     * @return collection of LOD chunks to render
     */
    public Collection<LodChunkData> getVisibleLodChunks(int camChunkX, int camChunkZ,
                                                         int vanillaRenderDist) {
        int lodDist = ForgeConfigBridge.LOD.lodRenderDistance.get();
        List<LodChunkData> visible = new ArrayList<>();

        for (LodChunkData data : lodChunks.values()) {
            int dx = Math.abs(data.getChunkX() - camChunkX);
            int dz = Math.abs(data.getChunkZ() - camChunkZ);

            // Only render LOD chunks beyond vanilla render distance
            if (dx > vanillaRenderDist || dz > vanillaRenderDist) {
                // But within LOD render distance
                if (dx <= lodDist && dz <= lodDist) {
                    visible.add(data);
                }
            }
        }

        return visible;
    }

    /**
     * Get the renderer.
     */
    public ClientLodRenderer getRenderer() {
        return renderer;
    }

    /**
     * Save all dirty chunks to database.
     */
    public void flush() {
        if (database == null || !database.isOpen()) return;

        int saved = 0;
        for (LodChunkData data : lodChunks.values()) {
            if (data.isDirty()) {
                database.saveChunk(data);
                saved++;
            }
        }
        database.flush();
        if (saved > 0) {
            LOGGER.debug("Flushed {} dirty LOD chunks to database", saved);
        }
    }

    /**
     * Shutdown the LOD system.
     */
    public void shutdown() {
        if (!initialized) return;

        flush();

        if (database != null) {
            database.close();
            database = null;
        }

        renderer.dispose();
        lodChunks.clear();
        currentDimension = "";
        initialized = false;

        LOGGER.debug("LOD system shutdown");
    }

    /**
     * Load existing LOD data from the database for the current region.
     */
    private void loadFromDatabase() {
        if (database == null || !database.isOpen()) return;

        // Load chunks around spawn/last position (256 chunk radius)
        database.loadRegion(-256, 256, -256, 256, data -> {
            long key = packKey(data.getChunkX(), data.getChunkZ());
            lodChunks.put(key, data);
        });

        LOGGER.debug("Loaded {} LOD chunks from database", lodChunks.size());
    }

    private static long packKey(int chunkX, int chunkZ) {
        return ((long) chunkX & 0xFFFFFFFFL) | (((long) chunkZ & 0xFFFFFFFFL) << 32);
    }

    // Statistics
    public int getLoadedChunkCount() { return lodChunks.size(); }
    public boolean isInitialized() { return initialized; }
    public String getCurrentDimension() { return currentDimension; }
}
