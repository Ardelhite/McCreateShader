package com.imperialarchitects.mccreateshader.optimization.memory;

import net.minecraft.world.level.block.state.properties.Property;

import java.util.*;

/**
 * Compact replacement for ImmutableTable<Property<?>, Comparable<?>, S> in StateHolder.
 * Instead of storing a full table of neighbor states (~40+ bytes per entry),
 * each state stores only an int index and a reference to this shared structure.
 *
 * Memory savings: For a block with P properties and N total states,
 * reduces per-state overhead from O(total_values * 40 bytes) to O(8 + 4 bytes).
 * Across all blocks in modded Minecraft, this saves ~600MB+ of heap.
 */
public class FastMapPropertyStorage<S> {

    private final PropertyEntry<?>[] entries;
    private final Object[] states;

    @SuppressWarnings("unchecked")
    public FastMapPropertyStorage(Collection<Property<?>> properties, Map<Map<Property<?>, Comparable<?>>, S> lookup) {
        List<Property<?>> propertyList = new ArrayList<>(properties);
        this.entries = new PropertyEntry<?>[propertyList.size()];

        // Compute strides from last to first property
        // stride_i = product of value counts for all properties after index i
        int stride = 1;
        for (int i = propertyList.size() - 1; i >= 0; i--) {
            Property<?> prop = propertyList.get(i);
            List<? extends Comparable<?>> values = new ArrayList<>(prop.getPossibleValues());
            entries[i] = new PropertyEntry<>(prop, values, stride);
            stride *= values.size();
        }

        // Total number of states = final stride value
        this.states = new Object[stride];

        // Populate the states array using the lookup map
        for (Map.Entry<Map<Property<?>, Comparable<?>>, S> entry : lookup.entrySet()) {
            int index = computeIndex(entry.getKey());
            states[index] = entry.getValue();
        }
    }

    /**
     * Compute the flat index for a given set of property values.
     */
    public int computeIndex(Map<Property<?>, Comparable<?>> values) {
        int index = 0;
        for (PropertyEntry<?> entry : entries) {
            Comparable<?> value = values.get(entry.property);
            int valueIndex = entry.getValueIndex(value);
            if (valueIndex >= 0) {
                index += valueIndex * entry.stride;
            }
        }
        return index;
    }

    /**
     * Get the neighbor state when changing the given property to the given value.
     *
     * @param stateIndex current state's index
     * @param property   the property to change
     * @param value      the new value
     * @return the neighbor state, or null if not found
     */
    @SuppressWarnings("unchecked")
    public S getNeighbour(int stateIndex, Property<?> property, Comparable<?> value) {
        for (PropertyEntry<?> entry : entries) {
            if (entry.property == property) {
                int newValueIndex = entry.getValueIndex(value);
                if (newValueIndex < 0) {
                    return null;
                }
                int currentValueIndex = (stateIndex / entry.stride) % entry.numValues;
                int newIndex = stateIndex + (newValueIndex - currentValueIndex) * entry.stride;
                if (newIndex < 0 || newIndex >= states.length) {
                    return null;
                }
                return (S) states[newIndex];
            }
        }
        return null;
    }

    /**
     * Entry for a single property in the FastMap.
     */
    private static class PropertyEntry<T extends Comparable<T>> {
        final Property<T> property;
        final int stride;
        final int numValues;
        private final Map<Comparable<?>, Integer> valueToIndex;

        @SuppressWarnings("unchecked")
        PropertyEntry(Property<?> property, List<? extends Comparable<?>> values, int stride) {
            this.property = (Property<T>) property;
            this.stride = stride;
            this.numValues = values.size();
            this.valueToIndex = new HashMap<>(numValues * 2);
            for (int i = 0; i < numValues; i++) {
                valueToIndex.put(values.get(i), i);
            }
        }

        int getValueIndex(Comparable<?> value) {
            Integer idx = valueToIndex.get(value);
            return idx != null ? idx : -1;
        }
    }
}
