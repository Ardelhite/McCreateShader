package com.novacraft.client.render.backend.vulkan;

import com.mojang.logging.LogUtils;
import com.novacraft.core.util.PlatformDetector;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.slf4j.Logger;

import java.nio.IntBuffer;

/**
 * macOS MoltenVK detection and configuration.
 * MoltenVK translates Vulkan API calls to Metal on Apple platforms.
 */
public final class MoltenVKSupport {

    private static final Logger LOGGER = LogUtils.getLogger();

    public static final String VK_KHR_PORTABILITY_ENUMERATION = "VK_KHR_portability_enumeration";
    public static final String VK_KHR_PORTABILITY_SUBSET = "VK_KHR_portability_subset";
    public static final int VK_INSTANCE_CREATE_ENUMERATE_PORTABILITY_BIT_KHR = 0x00000001;

    private static boolean moltenVKAvailable = false;

    private MoltenVKSupport() {}

    /**
     * Check if MoltenVK is available (macOS only).
     */
    public static boolean detect() {
        if (!PlatformDetector.isMacOS()) {
            moltenVKAvailable = false;
            return false;
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer count = stack.mallocInt(1);
            int result = VK12.vkEnumerateInstanceExtensionProperties((String) null, count, null);
            if (result == VK12.VK_SUCCESS && count.get(0) > 0) {
                var props = org.lwjgl.vulkan.VkExtensionProperties.calloc(count.get(0), stack);
                VK12.vkEnumerateInstanceExtensionProperties((String) null, count, props);
                for (int i = 0; i < count.get(0); i++) {
                    if (VK_KHR_PORTABILITY_ENUMERATION.equals(props.get(i).extensionNameString())) {
                        moltenVKAvailable = true;
                        LOGGER.info("MoltenVK detected: portability enumeration extension available");
                        return true;
                    }
                }
            }
        } catch (Exception e) {
            LOGGER.debug("MoltenVK detection failed: {}", e.getMessage());
        }

        moltenVKAvailable = false;
        return false;
    }

    public static boolean isMoltenVKAvailable() {
        return moltenVKAvailable;
    }

    /**
     * Check if a device extension is the portability subset (needed on MoltenVK).
     */
    public static boolean isPortabilitySubsetRequired() {
        return moltenVKAvailable;
    }
}
