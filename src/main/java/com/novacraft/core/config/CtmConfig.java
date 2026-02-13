package com.novacraft.core.config;

public class CtmConfig {

    public final ConfigValue<Boolean> enableCtm;
    public final ConfigValue<Boolean> enableHdTextures;
    public final ConfigValue<Integer> maxTextureResolution;
    public final ConfigValue<Boolean> enableOverlayMethod;
    public final ConfigValue<Boolean> generateMipmaps;

    public CtmConfig(ConfigValue<Boolean> enableCtm,
                     ConfigValue<Boolean> enableHdTextures,
                     ConfigValue<Integer> maxTextureResolution,
                     ConfigValue<Boolean> enableOverlayMethod,
                     ConfigValue<Boolean> generateMipmaps) {
        this.enableCtm = enableCtm;
        this.enableHdTextures = enableHdTextures;
        this.maxTextureResolution = maxTextureResolution;
        this.enableOverlayMethod = enableOverlayMethod;
        this.generateMipmaps = generateMipmaps;
    }
}
