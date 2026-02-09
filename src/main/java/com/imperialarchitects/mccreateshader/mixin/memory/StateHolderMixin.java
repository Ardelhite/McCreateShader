package com.imperialarchitects.mccreateshader.mixin.memory;

import com.google.common.collect.ImmutableMap;
import com.google.common.collect.Table;
import com.imperialarchitects.mccreateshader.optimization.memory.FastMapPropertyStorage;
import com.imperialarchitects.mccreateshader.optimization.memory.IFastMapStateHolder;
import net.minecraft.world.level.block.state.StateHolder;
import net.minecraft.world.level.block.state.properties.Property;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.lang.ref.WeakReference;
import java.util.Map;

/**
 * Replaces the ImmutableTable-based neighbor lookup in StateHolder with
 * a compact FastMapPropertyStorage. This eliminates ~600MB+ of heap usage
 * by replacing O(values * 40 bytes) per state with O(12 bytes) per state.
 */
@Mixin(StateHolder.class)
public abstract class StateHolderMixin<O, S extends StateHolder<O, S>> implements IFastMapStateHolder<S> {

    @Shadow
    protected ImmutableMap<Property<?>, Comparable<?>> values;

    @Shadow
    private Table<Property<?>, Comparable<?>, S> neighbours;

    @Unique
    private FastMapPropertyStorage<S> mccs$fastMap;

    @Unique
    private int mccs$stateIndex;

    // Cache to share FastMap across all states of the same block type.
    // Uses WeakReference for the key to allow GC after StateDefinition construction.
    @Unique
    private static WeakReference<Object> mccs$lastLookupRef = new WeakReference<>(null);

    @Unique
    private static FastMapPropertyStorage<?> mccs$cachedFastMap;

    @Override
    public FastMapPropertyStorage<S> mccs$getFastMap() {
        return mccs$fastMap;
    }

    @Override
    public void mccs$setFastMap(FastMapPropertyStorage<S> map) {
        this.mccs$fastMap = map;
    }

    @Override
    public int mccs$getStateIndex() {
        return mccs$stateIndex;
    }

    @Override
    public void mccs$setStateIndex(int index) {
        this.mccs$stateIndex = index;
    }

    /**
     * Replace the vanilla populateNeighbours with FastMap construction.
     * Instead of building a full ImmutableTable, we build a compact FastMap
     * and compute this state's index into it.
     */
    @SuppressWarnings("unchecked")
    @Inject(method = "populateNeighbours", at = @At("HEAD"), cancellable = true)
    private void mccs$onPopulateNeighbours(Map<Map<Property<?>, Comparable<?>>, S> lookup, CallbackInfo ci) {
        FastMapPropertyStorage<S> fastMap;

        // Share the FastMap across all states of the same block type.
        // StateDefinition calls populateNeighbours in a loop with the same lookup map.
        if (mccs$lastLookupRef.get() == lookup) {
            fastMap = (FastMapPropertyStorage<S>) mccs$cachedFastMap;
        } else {
            fastMap = new FastMapPropertyStorage<>(this.values.keySet(), lookup);
            mccs$lastLookupRef = new WeakReference<>(lookup);
            mccs$cachedFastMap = fastMap;
        }

        this.mccs$fastMap = fastMap;
        this.mccs$stateIndex = fastMap.computeIndex(this.values);

        // Null out the neighbours table to free memory.
        // The @Redirect on setValue handles null gracefully.
        this.neighbours = null;

        ci.cancel();
    }

    /**
     * Redirect the Table.get() call in setValue to use FastMap lookup instead.
     * Even though neighbours is null, the redirect intercepts the call before NPE.
     */
    @Redirect(
            method = "setValue",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/google/common/collect/Table;get(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;"
            )
    )
    private Object mccs$redirectNeighbourLookup(Table<?, ?, ?> table, Object property, Object value) {
        return this.mccs$fastMap.getNeighbour(
                this.mccs$stateIndex,
                (Property<?>) property,
                (Comparable<?>) value
        );
    }
}
