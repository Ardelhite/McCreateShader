package com.imperialarchitects.mccreateshader.optimization.memory;

import net.minecraft.nbt.Tag;

import java.util.HashMap;
import java.util.Map;

/**
 * Optimizes CompoundTag memory usage by:
 * 1. Using a smaller initial capacity for the backing HashMap
 * 2. Interning commonly-used NBT key strings (e.g. "id", "x", "y", "z", "Count")
 *
 * NBT key interning is performed via a custom HashMap subclass that
 * interns all string keys on put(). This saves memory when thousands of
 * CompoundTags share the same key strings (chunk loading, entity data, etc.).
 */
public final class LazyNbtInitializer {

    private LazyNbtInitializer() {}

    /**
     * Create an optimized HashMap for CompoundTag storage.
     * Uses a smaller initial capacity (most tags have <8 entries)
     * and interns string keys to reduce duplicate String allocations.
     */
    public static HashMap<String, Tag> createOptimizedMap() {
        return new InternedKeyHashMap<>(4);
    }

    /**
     * HashMap subclass that interns all String keys on insertion.
     * Common NBT keys like "id", "x", "y", "z", "Count", "Slot", "Damage"
     * are shared across all CompoundTag instances instead of being duplicated.
     */
    static final class InternedKeyHashMap<V> extends HashMap<String, V> {
        private static final long serialVersionUID = 1L;

        InternedKeyHashMap(int initialCapacity) {
            super(initialCapacity);
        }

        InternedKeyHashMap(Map<? extends String, ? extends V> m) {
            super(m.size());
            putAll(m);
        }

        @Override
        public V put(String key, V value) {
            return super.put(key.intern(), value);
        }

        @Override
        public void putAll(Map<? extends String, ? extends V> m) {
            for (Entry<? extends String, ? extends V> entry : m.entrySet()) {
                put(entry.getKey(), entry.getValue());
            }
        }

        @Override
        public V putIfAbsent(String key, V value) {
            return super.putIfAbsent(key.intern(), value);
        }
    }
}
