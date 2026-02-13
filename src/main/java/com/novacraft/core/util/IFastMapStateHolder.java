package com.novacraft.core.util;

/**
 * Duck interface added to StateHolder via Mixin.
 * Provides access to FastMap data for compact property lookups.
 */
public interface IFastMapStateHolder<S> {

    FastMapPropertyStorage<S> mccs$getFastMap();

    void mccs$setFastMap(FastMapPropertyStorage<S> map);

    int mccs$getStateIndex();

    void mccs$setStateIndex(int index);
}
