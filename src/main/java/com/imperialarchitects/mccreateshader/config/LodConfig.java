package com.imperialarchitects.mccreateshader.config;

import net.minecraftforge.common.ForgeConfigSpec;

public class LodConfig {

    public final ForgeConfigSpec.BooleanValue enableLod;
    public final ForgeConfigSpec.IntValue lodRenderDistance;
    public final ForgeConfigSpec.EnumValue<LodDetail> lodDetail;
    public final ForgeConfigSpec.BooleanValue enableLodDatabase;

    public enum LodDetail {
        FULL, HALF, QUARTER, MINIMAL
    }

    LodConfig(ForgeConfigSpec.Builder builder) {
        builder.comment("Level of Detail (Distant Horizons-like) settings")
                .push("lod");

        enableLod = builder
                .comment("Enable LOD rendering for distant chunks")
                .define("enableLod", false);

        lodRenderDistance = builder
                .comment("LOD render distance in chunks (beyond vanilla render distance)")
                .defineInRange("lodRenderDistance", 128, 32, 512);

        lodDetail = builder
                .comment("LOD mesh detail level: FULL, HALF, QUARTER, MINIMAL")
                .defineEnum("lodDetail", LodDetail.HALF);

        enableLodDatabase = builder
                .comment("Persist LOD data to SQLite database per dimension")
                .define("enableLodDatabase", true);

        builder.pop();
    }
}
