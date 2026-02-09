package com.imperialarchitects.mccreateshader.gui;

import com.imperialarchitects.mccreateshader.McCreateShader;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraftforge.client.settings.KeyConflictContext;
import org.lwjgl.glfw.GLFW;

/**
 * Key bindings for McCreateShader.
 * Registered during client setup via RegisterKeyMappingsEvent.
 */
public final class MccsKeyBindings {

    private static final String CATEGORY = "key.categories." + McCreateShader.MOD_ID;

    /** Open McCreateShader settings screen. Default: F8 */
    public static final KeyMapping OPEN_SETTINGS = new KeyMapping(
            "key." + McCreateShader.MOD_ID + ".settings",
            KeyConflictContext.IN_GAME,
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_F8,
            CATEGORY
    );

    /** Toggle debug overlay. Default: unbound */
    public static final KeyMapping TOGGLE_DEBUG = new KeyMapping(
            "key." + McCreateShader.MOD_ID + ".debug_overlay",
            KeyConflictContext.IN_GAME,
            InputConstants.UNKNOWN,
            CATEGORY
    );

    /** Open shader pack selection. Default: unbound */
    public static final KeyMapping OPEN_SHADERS = new KeyMapping(
            "key." + McCreateShader.MOD_ID + ".shader_packs",
            KeyConflictContext.IN_GAME,
            InputConstants.UNKNOWN,
            CATEGORY
    );

    private MccsKeyBindings() {}
}
