package com.novacraft.client.render.backend.vulkan;

import com.mojang.logging.LogUtils;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;
import org.slf4j.Logger;

import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.List;

import static com.novacraft.client.render.backend.vulkan.VulkanUtil.vkCheck;

/**
 * Manages VkInstance creation, validation layers, and debug messenger.
 */
public final class VulkanInstance {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final boolean ENABLE_VALIDATION = Boolean.getBoolean("novacraft.vulkan.validation");

    private VkInstance instance;
    private long debugMessenger = VK12.VK_NULL_HANDLE;

    public void create() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            // Application info
            VkApplicationInfo appInfo = VkApplicationInfo.calloc(stack)
                    .sType(VK12.VK_STRUCTURE_TYPE_APPLICATION_INFO)
                    .pApplicationName(stack.UTF8("NovaCraft Renderer"))
                    .applicationVersion(VK12.VK_MAKE_VERSION(1, 0, 0))
                    .pEngineName(stack.UTF8("NovaCraft"))
                    .engineVersion(VK12.VK_MAKE_VERSION(1, 0, 0))
                    .apiVersion(VK12.VK_API_VERSION_1_2);

            // Required extensions
            List<String> extensions = new ArrayList<>();
            extensions.add(KHRSurface.VK_KHR_SURFACE_EXTENSION_NAME);

            // Platform-specific surface extension
            String os = System.getProperty("os.name", "").toLowerCase();
            if (os.contains("win")) {
                extensions.add("VK_KHR_win32_surface");
            } else if (os.contains("mac")) {
                extensions.add("VK_EXT_metal_surface");
            } else {
                extensions.add("VK_KHR_xlib_surface");
            }

            // MoltenVK portability
            boolean useMoltenVK = MoltenVKSupport.detect();
            if (useMoltenVK) {
                extensions.add(MoltenVKSupport.VK_KHR_PORTABILITY_ENUMERATION);
            }

            // Validation layers
            if (ENABLE_VALIDATION) {
                extensions.add(EXTDebugUtils.VK_EXT_DEBUG_UTILS_EXTENSION_NAME);
            }

            PointerBuffer ppExtensions = stack.mallocPointer(extensions.size());
            for (String ext : extensions) {
                ppExtensions.put(stack.UTF8(ext));
            }
            ppExtensions.flip();

            // Validation layers
            PointerBuffer ppLayers = null;
            if (ENABLE_VALIDATION && isValidationLayerAvailable(stack)) {
                ppLayers = stack.pointers(stack.UTF8("VK_LAYER_KHRONOS_validation"));
            }

            // Create info
            VkInstanceCreateInfo createInfo = VkInstanceCreateInfo.calloc(stack)
                    .sType(VK12.VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO)
                    .pApplicationInfo(appInfo)
                    .ppEnabledExtensionNames(ppExtensions)
                    .ppEnabledLayerNames(ppLayers);

            if (useMoltenVK) {
                createInfo.flags(MoltenVKSupport.VK_INSTANCE_CREATE_ENUMERATE_PORTABILITY_BIT_KHR);
            }

            // Create instance
            PointerBuffer pInstance = stack.mallocPointer(1);
            vkCheck(VK12.vkCreateInstance(createInfo, null, pInstance), "vkCreateInstance");
            instance = new VkInstance(pInstance.get(0), createInfo);

            LOGGER.info("Vulkan instance created (API 1.2, {} extensions)", extensions.size());

            // Setup debug messenger
            if (ENABLE_VALIDATION && ppLayers != null) {
                setupDebugMessenger(stack);
            }
        }
    }

    private boolean isValidationLayerAvailable(MemoryStack stack) {
        IntBuffer count = stack.mallocInt(1);
        VK12.vkEnumerateInstanceLayerProperties(count, null);
        if (count.get(0) == 0) return false;

        VkLayerProperties.Buffer layers = VkLayerProperties.calloc(count.get(0), stack);
        VK12.vkEnumerateInstanceLayerProperties(count, layers);

        for (int i = 0; i < count.get(0); i++) {
            if ("VK_LAYER_KHRONOS_validation".equals(layers.get(i).layerNameString())) {
                return true;
            }
        }
        return false;
    }

    private void setupDebugMessenger(MemoryStack stack) {
        VkDebugUtilsMessengerCreateInfoEXT debugInfo = VkDebugUtilsMessengerCreateInfoEXT.calloc(stack)
                .sType(EXTDebugUtils.VK_STRUCTURE_TYPE_DEBUG_UTILS_MESSENGER_CREATE_INFO_EXT)
                .messageSeverity(EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_SEVERITY_WARNING_BIT_EXT |
                        EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_SEVERITY_ERROR_BIT_EXT)
                .messageType(EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_TYPE_GENERAL_BIT_EXT |
                        EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_TYPE_VALIDATION_BIT_EXT |
                        EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_TYPE_PERFORMANCE_BIT_EXT)
                .pfnUserCallback((severity, type, pCallbackData, pUserData) -> {
                    VkDebugUtilsMessengerCallbackDataEXT data =
                            VkDebugUtilsMessengerCallbackDataEXT.create(pCallbackData);
                    if ((severity & EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_SEVERITY_ERROR_BIT_EXT) != 0) {
                        LOGGER.error("Vulkan: {}", data.pMessageString());
                    } else {
                        LOGGER.warn("Vulkan: {}", data.pMessageString());
                    }
                    return VK12.VK_FALSE;
                });

        LongBuffer pMessenger = stack.mallocLong(1);
        if (EXTDebugUtils.vkCreateDebugUtilsMessengerEXT(instance, debugInfo, null, pMessenger) == VK12.VK_SUCCESS) {
            debugMessenger = pMessenger.get(0);
        }
    }

    public void destroy() {
        if (debugMessenger != VK12.VK_NULL_HANDLE) {
            EXTDebugUtils.vkDestroyDebugUtilsMessengerEXT(instance, debugMessenger, null);
            debugMessenger = VK12.VK_NULL_HANDLE;
        }
        if (instance != null) {
            VK12.vkDestroyInstance(instance, null);
            instance = null;
        }
    }

    public VkInstance getInstance() {
        return instance;
    }
}
