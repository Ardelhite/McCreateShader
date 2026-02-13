package com.novacraft.client.gui;

import com.novacraft.forge.NovaCraftMod;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.neoforged.neoforge.client.settings.KeyConflictContext;
import org.lwjgl.glfw.GLFW;

/**
 * Key bindings for NovaCraftMod.
 * Registered during client setup via RegisterKeyMappingsEvent.
 */
public final class KeyBindings {

    private static final String CATEGORY = "key.categories." + NovaCraftMod.MOD_ID;

    /** Open NovaCraftMod settings screen. Default: F8 */
    public static final KeyMapping OPEN_SETTINGS = new KeyMapping(
            "key." + NovaCraftMod.MOD_ID + ".settings",
            KeyConflictContext.IN_GAME,
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_F8,
            CATEGORY
    );

    /** Toggle debug overlay. Default: unbound */
    public static final KeyMapping TOGGLE_DEBUG = new KeyMapping(
            "key." + NovaCraftMod.MOD_ID + ".debug_overlay",
            KeyConflictContext.IN_GAME,
            InputConstants.UNKNOWN,
            CATEGORY
    );

    /** Open shader pack selection. Default: unbound */
    public static final KeyMapping OPEN_SHADERS = new KeyMapping(
            "key." + NovaCraftMod.MOD_ID + ".shader_packs",
            KeyConflictContext.IN_GAME,
            InputConstants.UNKNOWN,
            CATEGORY
    );

    private KeyBindings() {}
}
