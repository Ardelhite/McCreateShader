package com.imperialarchitects.mccreateshader.lod;

import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;

/**
 * SQLite-based persistent storage for LOD chunk data.
 * Each dimension has its own database file.
 *
 * Database location: .minecraft/mccs-lod/<dimension_key>.db
 *
 * Schema:
 *   lod_chunks(chunk_x INT, chunk_z INT, data BLOB, last_updated INT)
 *   PRIMARY KEY (chunk_x, chunk_z)
 */
public final class LodDatabase {

    private static final Logger LOGGER = LogUtils.getLogger();

    private static final String CREATE_TABLE = """
            CREATE TABLE IF NOT EXISTS lod_chunks (
                chunk_x INTEGER NOT NULL,
                chunk_z INTEGER NOT NULL,
                data BLOB NOT NULL,
                last_updated INTEGER NOT NULL,
                PRIMARY KEY (chunk_x, chunk_z)
            )""";

    private static final String INSERT_OR_REPLACE = """
            INSERT OR REPLACE INTO lod_chunks (chunk_x, chunk_z, data, last_updated)
            VALUES (?, ?, ?, ?)""";

    private static final String SELECT_CHUNK = """
            SELECT data, last_updated FROM lod_chunks WHERE chunk_x = ? AND chunk_z = ?""";

    private static final String DELETE_CHUNK = """
            DELETE FROM lod_chunks WHERE chunk_x = ? AND chunk_z = ?""";

    private static final String COUNT_CHUNKS = """
            SELECT COUNT(*) FROM lod_chunks""";

    private static final String SELECT_REGION = """
            SELECT chunk_x, chunk_z, data, last_updated FROM lod_chunks
            WHERE chunk_x >= ? AND chunk_x < ? AND chunk_z >= ? AND chunk_z < ?""";

    private Connection connection;
    private PreparedStatement insertStmt;
    private PreparedStatement selectStmt;
    private PreparedStatement deleteStmt;
    private PreparedStatement regionStmt;

    private final Path dbPath;
    private boolean open = false;

    /**
     * Create a database for the given dimension.
     *
     * @param baseDir  base directory for LOD databases
     * @param dimensionKey dimension identifier (e.g., "overworld", "the_nether")
     */
    public LodDatabase(Path baseDir, String dimensionKey) {
        String safeName = dimensionKey.replace(':', '_').replace('/', '_');
        this.dbPath = baseDir.resolve(safeName + ".db");
    }

    /**
     * Open the database connection and initialize tables.
     */
    public synchronized void open() {
        if (open) return;

        try {
            Files.createDirectories(dbPath.getParent());

            // In Forge's modular classloading, DriverManager can't find the SQLite driver
            // because it uses the caller's classloader. Load the driver directly instead.
            java.sql.Driver driver = (java.sql.Driver) Class.forName(
                    "org.sqlite.JDBC", true, ClassLoader.getSystemClassLoader())
                    .getDeclaredConstructor().newInstance();
            connection = driver.connect("jdbc:sqlite:" + dbPath, new java.util.Properties());

            // Performance settings for write-heavy LOD workload
            try (Statement stmt = connection.createStatement()) {
                stmt.execute("PRAGMA journal_mode=WAL");
                stmt.execute("PRAGMA synchronous=NORMAL");
                stmt.execute("PRAGMA cache_size=10000");
                stmt.execute("PRAGMA temp_store=MEMORY");
                stmt.execute(CREATE_TABLE);
            }

            insertStmt = connection.prepareStatement(INSERT_OR_REPLACE);
            selectStmt = connection.prepareStatement(SELECT_CHUNK);
            deleteStmt = connection.prepareStatement(DELETE_CHUNK);
            regionStmt = connection.prepareStatement(SELECT_REGION);

            open = true;
            LOGGER.info("LOD database opened: {}", dbPath);

        } catch (Exception e) {
            LOGGER.error("Failed to open LOD database: {}", dbPath, e);
            close();
        }
    }

    /**
     * Save LOD chunk data to the database.
     */
    public synchronized void saveChunk(LodChunkData data) {
        if (!open) return;

        try {
            insertStmt.setInt(1, data.getChunkX());
            insertStmt.setInt(2, data.getChunkZ());
            insertStmt.setBytes(3, data.serialize());
            insertStmt.setLong(4, data.getLastUpdated());
            insertStmt.executeUpdate();
            data.setDirty(false);
        } catch (SQLException e) {
            LOGGER.error("Failed to save LOD chunk ({}, {})", data.getChunkX(), data.getChunkZ(), e);
        }
    }

    /**
     * Load LOD chunk data from the database.
     *
     * @return the chunk data, or null if not found
     */
    public synchronized LodChunkData loadChunk(int chunkX, int chunkZ) {
        if (!open) return null;

        try {
            selectStmt.setInt(1, chunkX);
            selectStmt.setInt(2, chunkZ);

            try (ResultSet rs = selectStmt.executeQuery()) {
                if (rs.next()) {
                    byte[] blob = rs.getBytes(1);
                    long lastUpdated = rs.getLong(2);
                    LodChunkData data = LodChunkData.deserialize(chunkX, chunkZ, blob);
                    data.setLastUpdated(lastUpdated);
                    return data;
                }
            }
        } catch (SQLException e) {
            LOGGER.error("Failed to load LOD chunk ({}, {})", chunkX, chunkZ, e);
        }
        return null;
    }

    /**
     * Load all chunks in a region (rectangular area).
     *
     * @param callback called for each loaded chunk
     */
    public synchronized void loadRegion(int minChunkX, int maxChunkX,
                                        int minChunkZ, int maxChunkZ,
                                        ChunkLoadCallback callback) {
        if (!open) return;

        try {
            regionStmt.setInt(1, minChunkX);
            regionStmt.setInt(2, maxChunkX);
            regionStmt.setInt(3, minChunkZ);
            regionStmt.setInt(4, maxChunkZ);

            try (ResultSet rs = regionStmt.executeQuery()) {
                while (rs.next()) {
                    int cx = rs.getInt(1);
                    int cz = rs.getInt(2);
                    byte[] blob = rs.getBytes(3);
                    long lastUpdated = rs.getLong(4);
                    LodChunkData data = LodChunkData.deserialize(cx, cz, blob);
                    data.setLastUpdated(lastUpdated);
                    callback.onChunkLoaded(data);
                }
            }
        } catch (SQLException e) {
            LOGGER.error("Failed to load LOD region [{},{} to {},{}]",
                    minChunkX, minChunkZ, maxChunkX, maxChunkZ, e);
        }
    }

    /**
     * Delete a chunk from the database.
     */
    public synchronized void deleteChunk(int chunkX, int chunkZ) {
        if (!open) return;

        try {
            deleteStmt.setInt(1, chunkX);
            deleteStmt.setInt(2, chunkZ);
            deleteStmt.executeUpdate();
        } catch (SQLException e) {
            LOGGER.error("Failed to delete LOD chunk ({}, {})", chunkX, chunkZ, e);
        }
    }

    /**
     * Get the total number of stored chunks.
     */
    public synchronized int getChunkCount() {
        if (!open) return 0;

        try (Statement stmt = connection.createStatement();
             ResultSet rs = stmt.executeQuery(COUNT_CHUNKS)) {
            if (rs.next()) return rs.getInt(1);
        } catch (SQLException e) {
            LOGGER.error("Failed to count LOD chunks", e);
        }
        return 0;
    }

    /**
     * Flush pending writes (commit WAL).
     */
    public synchronized void flush() {
        if (!open) return;

        try (Statement stmt = connection.createStatement()) {
            stmt.execute("PRAGMA wal_checkpoint(PASSIVE)");
        } catch (SQLException e) {
            LOGGER.debug("WAL checkpoint failed: {}", e.getMessage());
        }
    }

    /**
     * Close the database connection.
     */
    public synchronized void close() {
        try {
            if (insertStmt != null) insertStmt.close();
            if (selectStmt != null) selectStmt.close();
            if (deleteStmt != null) deleteStmt.close();
            if (regionStmt != null) regionStmt.close();
            if (connection != null) connection.close();
        } catch (SQLException e) {
            LOGGER.error("Error closing LOD database", e);
        }

        insertStmt = null;
        selectStmt = null;
        deleteStmt = null;
        regionStmt = null;
        connection = null;
        open = false;
    }

    public boolean isOpen() { return open; }
    public Path getDbPath() { return dbPath; }

    @FunctionalInterface
    public interface ChunkLoadCallback {
        void onChunkLoaded(LodChunkData data);
    }
}
