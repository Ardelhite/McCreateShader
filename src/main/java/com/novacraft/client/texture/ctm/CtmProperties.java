package com.novacraft.client.texture.ctm;

import com.mojang.logging.LogUtils;
import net.minecraft.resources.ResourceLocation;
import org.slf4j.Logger;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Parser for OptiFine-compatible CTM property files.
 *
 * Format (subset of OptiFine CTM .properties):
 *   method=ctm|horizontal|vertical|overlay|fixed|random|repeat
 *   matchBlocks=minecraft:glass minecraft:glass_pane
 *   matchTiles=block/glass
 *   tiles=0-46          (for ctm method: 47 tiles)
 *   connect=block|tile|material
 *   faces=all|sides|top|bottom
 *   weight=0            (priority, higher = later)
 */
public final class CtmProperties {

    private static final Logger LOGGER = LogUtils.getLogger();

    private final String method;
    private final List<ResourceLocation> matchBlocks;
    private final List<String> matchTiles;
    private final String tilesSpec;
    private final String connect;
    private final Set<String> faces;
    private final int weight;
    private final ResourceLocation basePath;
    private final List<ResourceLocation> tileLocations;

    private CtmProperties(String method, List<ResourceLocation> matchBlocks,
                           List<String> matchTiles, String tilesSpec,
                           String connect, Set<String> faces, int weight,
                           ResourceLocation basePath, List<ResourceLocation> tileLocations) {
        this.method = method;
        this.matchBlocks = matchBlocks;
        this.matchTiles = matchTiles;
        this.tilesSpec = tilesSpec;
        this.connect = connect;
        this.faces = faces;
        this.weight = weight;
        this.basePath = basePath;
        this.tileLocations = tileLocations;
    }

    /**
     * Parse a CTM .properties file.
     *
     * @param input the input stream of the properties file
     * @param propertiesPath resource path to the .properties file (for resolving relative tile paths)
     * @return parsed properties, or null on parse failure
     */
    public static CtmProperties parse(InputStream input, ResourceLocation propertiesPath) {
        try {
            Properties props = new Properties();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(input, StandardCharsets.UTF_8))) {
                props.load(reader);
            }

            String method = props.getProperty("method", "ctm").toLowerCase(Locale.ROOT);

            // Parse matchBlocks
            List<ResourceLocation> matchBlocks = new ArrayList<>();
            String matchBlocksStr = props.getProperty("matchBlocks", "");
            if (!matchBlocksStr.isEmpty()) {
                for (String block : matchBlocksStr.trim().split("\\s+")) {
                    matchBlocks.add(ResourceLocation.parse(block));
                }
            }

            // Parse matchTiles
            List<String> matchTiles = new ArrayList<>();
            String matchTilesStr = props.getProperty("matchTiles", "");
            if (!matchTilesStr.isEmpty()) {
                for (String tile : matchTilesStr.trim().split("\\s+")) {
                    matchTiles.add(tile);
                }
            }

            String tilesSpec = props.getProperty("tiles", "");
            String connect = props.getProperty("connect", "block");

            // Parse faces
            Set<String> faces = new HashSet<>();
            String facesStr = props.getProperty("faces", "all");
            for (String face : facesStr.trim().split("\\s+")) {
                faces.add(face.toLowerCase(Locale.ROOT));
            }

            int weight = 0;
            try {
                weight = Integer.parseInt(props.getProperty("weight", "0"));
            } catch (NumberFormatException ignored) {}

            // Resolve tile texture locations relative to the properties file
            ResourceLocation basePath = resolveBasePath(propertiesPath);
            List<ResourceLocation> tileLocations = resolveTiles(tilesSpec, basePath);

            return new CtmProperties(method, matchBlocks, matchTiles, tilesSpec,
                    connect, faces, weight, basePath, tileLocations);

        } catch (IOException e) {
            LOGGER.error("Failed to parse CTM properties: {}", propertiesPath, e);
            return null;
        }
    }

    /**
     * Resolve the base directory path from a properties file location.
     */
    private static ResourceLocation resolveBasePath(ResourceLocation propertiesPath) {
        String path = propertiesPath.getPath();
        int lastSlash = path.lastIndexOf('/');
        String dir = lastSlash >= 0 ? path.substring(0, lastSlash) : "";
        return ResourceLocation.fromNamespaceAndPath(propertiesPath.getNamespace(), dir);
    }

    /**
     * Resolve tile specifications to texture resource locations.
     * Supports: "0-46" (range), "0 1 2 3" (space-separated), "name1 name2" (named)
     */
    private static List<ResourceLocation> resolveTiles(String tilesSpec, ResourceLocation basePath) {
        List<ResourceLocation> tiles = new ArrayList<>();
        if (tilesSpec.isEmpty()) return tiles;

        for (String part : tilesSpec.trim().split("\\s+")) {
            if (part.contains("-")) {
                // Range: "0-46"
                String[] range = part.split("-", 2);
                try {
                    int start = Integer.parseInt(range[0]);
                    int end = Integer.parseInt(range[1]);
                    for (int i = start; i <= end; i++) {
                        tiles.add(ResourceLocation.fromNamespaceAndPath(basePath.getNamespace(),
                                basePath.getPath() + "/" + i));
                    }
                } catch (NumberFormatException e) {
                    // Treat as named tile
                    tiles.add(ResourceLocation.fromNamespaceAndPath(basePath.getNamespace(),
                            basePath.getPath() + "/" + part));
                }
            } else {
                // Single tile (numeric or named)
                tiles.add(ResourceLocation.fromNamespaceAndPath(basePath.getNamespace(),
                        basePath.getPath() + "/" + part));
            }
        }
        return tiles;
    }

    // Accessors
    public String getMethod() { return method; }
    public List<ResourceLocation> getMatchBlocks() { return matchBlocks; }
    public List<String> getMatchTiles() { return matchTiles; }
    public String getTilesSpec() { return tilesSpec; }
    public String getConnect() { return connect; }
    public Set<String> getFaces() { return faces; }
    public int getWeight() { return weight; }
    public ResourceLocation getBasePath() { return basePath; }
    public List<ResourceLocation> getTileLocations() { return tileLocations; }
    public int getTileCount() { return tileLocations.size(); }

    /**
     * Check if this CTM definition applies to a specific face.
     */
    public boolean appliesTo(String faceName) {
        return faces.contains("all") || faces.contains(faceName);
    }
}
