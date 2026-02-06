package com.imperialarchitects.mccreateshader;

import com.mojang.logging.LogUtils;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.common.Mod;
import org.slf4j.Logger;

@Mod(McCreateShader.MOD_ID)
public class McCreateShader {
    public static final String MOD_ID = "mccreateshader";
    private static final Logger LOGGER = LogUtils.getLogger();

    public McCreateShader() {
        MinecraftForge.EVENT_BUS.register(this);
        LOGGER.info("McCreateShader initialized");
    }
}
