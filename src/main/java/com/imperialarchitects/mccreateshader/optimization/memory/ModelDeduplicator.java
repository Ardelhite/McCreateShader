package com.imperialarchitects.mccreateshader.optimization.memory;

import com.mojang.logging.LogUtils;
import org.apache.commons.lang3.tuple.Pair;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;
import org.slf4j.Logger;

import java.util.*;
import java.util.function.Predicate;

/**
 * Deduplicates identical BakedModel instances within MultiPartBakedModel selectors.
 * When multiple selectors reference structurally identical models, they are
 * replaced with a single shared reference.
 */
public final class ModelDeduplicator {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static long totalSelectors = 0;
    private static long deduplicatedSelectors = 0;

    private ModelDeduplicator() {}

    /**
     * Deduplicate BakedModel references within a MultiPartBakedModel's selector list.
     * Models are compared by their quad content for each face direction.
     */
    public static void deduplicateSelectors(List<Pair<Predicate<BlockState>, BakedModel>> selectors) {
        if (selectors == null || selectors.size() <= 1) return;

        totalSelectors += selectors.size();

        // Map from content hash to canonical model
        Map<Long, BakedModel> canonical = new HashMap<>();
        RandomSource random = RandomSource.create(42L);

        for (int i = 0; i < selectors.size(); i++) {
            Pair<Predicate<BlockState>, BakedModel> pair = selectors.get(i);
            BakedModel model = pair.getRight();
            long hash = computeModelHash(model, random);

            BakedModel existing = canonical.get(hash);
            if (existing != null && existing != model) {
                // Replace with canonical instance
                try {
                    selectors.set(i, Pair.of(pair.getLeft(), existing));
                    deduplicatedSelectors++;
                } catch (UnsupportedOperationException e) {
                    // List is immutable, skip deduplication
                    return;
                }
            } else {
                canonical.putIfAbsent(hash, model);
            }
        }
    }

    @SuppressWarnings("deprecation")
    private static long computeModelHash(BakedModel model, RandomSource random) {
        long hash = 0;
        // Hash quads for each face direction + null (non-directional)
        for (Direction dir : Direction.values()) {
            List<BakedQuad> quads = model.getQuads(null, dir, random);
            hash = hash * 31 + quads.size();
            for (BakedQuad quad : quads) {
                hash = hash * 31 + Arrays.hashCode(quad.getVertices());
                hash = hash * 31 + quad.getTintIndex();
            }
        }
        // Non-directional quads
        List<BakedQuad> quads = model.getQuads(null, null, random);
        hash = hash * 31 + quads.size();
        for (BakedQuad quad : quads) {
            hash = hash * 31 + Arrays.hashCode(quad.getVertices());
        }
        return hash;
    }

    public static void logStats() {
        if (totalSelectors > 0) {
            LOGGER.info("ModelDeduplicator: {} total selectors, {} deduplicated",
                    totalSelectors, deduplicatedSelectors);
        }
    }

    public static void resetStats() {
        totalSelectors = 0;
        deduplicatedSelectors = 0;
    }
}
