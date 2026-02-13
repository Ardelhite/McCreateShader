package com.novacraft.core.config;

public class LodConfig {

    public enum LodDetail {
        FULL, HALF, QUARTER, MINIMAL
    }

    public final ConfigValue<Boolean> enableLod;
    public final ConfigValue<Integer> lodRenderDistance;
    public final ConfigValue<LodDetail> lodDetail;
    public final ConfigValue<Boolean> enableLodDatabase;

    public LodConfig(ConfigValue<Boolean> enableLod,
                     ConfigValue<Integer> lodRenderDistance,
                     ConfigValue<LodDetail> lodDetail,
                     ConfigValue<Boolean> enableLodDatabase) {
        this.enableLod = enableLod;
        this.lodRenderDistance = lodRenderDistance;
        this.lodDetail = lodDetail;
        this.enableLodDatabase = enableLodDatabase;
    }
}
