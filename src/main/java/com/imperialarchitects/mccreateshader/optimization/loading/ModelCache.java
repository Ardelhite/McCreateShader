package com.imperialarchitects.mccreateshader.optimization.loading;

import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * LRU (Least Recently Used) cache for arbitrary objects, primarily designed
 * for caching BakedModels. Evicts the least-recently-accessed entry when
 * the cache exceeds its maximum size.
 *
 * @param <K> key type
 * @param <V> value type
 */
public class ModelCache<K, V> {

    private static final Logger LOGGER = LogUtils.getLogger();

    private final LinkedHashMap<K, V> cache;
    private final int maxSize;
    private long hits;
    private long misses;

    public ModelCache(int maxSize) {
        this.maxSize = maxSize;
        this.cache = new LinkedHashMap<>(maxSize / 2, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<K, V> eldest) {
                return size() > ModelCache.this.maxSize;
            }
        };
    }

    public V get(K key) {
        V value = cache.get(key);
        if (value != null) {
            hits++;
        } else {
            misses++;
        }
        return value;
    }

    public void put(K key, V value) {
        cache.put(key, value);
    }

    public V computeIfAbsent(K key, java.util.function.Function<K, V> mappingFunction) {
        V value = cache.get(key);
        if (value != null) {
            hits++;
            return value;
        }
        misses++;
        value = mappingFunction.apply(key);
        if (value != null) {
            cache.put(key, value);
        }
        return value;
    }

    public void clear() {
        if (!cache.isEmpty()) {
            LOGGER.debug("ModelCache cleared: {} entries, {} hits, {} misses ({}% hit rate)",
                    cache.size(), hits, misses,
                    (hits + misses) > 0 ? (hits * 100 / (hits + misses)) : 0);
        }
        cache.clear();
        hits = 0;
        misses = 0;
    }

    public int size() {
        return cache.size();
    }

    public long getHits() { return hits; }
    public long getMisses() { return misses; }
}
