package com.imperialarchitects.mccreateshader.config;

import net.minecraftforge.common.ForgeConfigSpec;

public class CtmConfig {

    public final ForgeConfigSpec.BooleanValue enableCtm;
    public final ForgeConfigSpec.BooleanValue enableHdTextures;
    public final ForgeConfigSpec.IntValue maxTextureResolution;
    public final ForgeConfigSpec.BooleanValue enableOverlayMethod;
    public final ForgeConfigSpec.BooleanValue generateMipmaps;

    CtmConfig(ForgeConfigSpec.Builder builder) {
        builder.comment("Connected Textures & HD Texture settings")
                .push("ctm");

        enableCtm = builder
                .comment("Enable Connected Textures (OptiFine CTM compatible)")
                .define("enableCtm", true);

        enableHdTextures = builder
                .comment("Enable HD texture support (higher than 16x16 resolution)")
                .define("enableHdTextures", true);

        maxTextureResolution = builder
                .comment("Maximum texture resolution to load (e.g., 512 = 512x512)")
                .defineInRange("maxTextureResolution", 512, 16, 2048);

        enableOverlayMethod = builder
                .comment("Enable CTM overlay method (more complex, may reduce performance)")
                .define("enableOverlayMethod", true);

        generateMipmaps = builder
                .comment("Generate mipmaps for HD textures")
                .define("generateMipmaps", true);

        builder.pop();
    }
}
