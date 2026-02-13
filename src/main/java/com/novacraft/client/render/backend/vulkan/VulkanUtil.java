package com.novacraft.client.render.backend.vulkan;

import org.lwjgl.vulkan.KHRSurface;
import org.lwjgl.vulkan.KHRSwapchain;
import org.lwjgl.vulkan.VK12;

/**
 * Vulkan utility methods: error checking, format conversion.
 */
public final class VulkanUtil {

    private VulkanUtil() {}

    /**
     * Check a VkResult and throw if it indicates failure.
     */
    public static void vkCheck(int result, String operation) {
        if (result != VK12.VK_SUCCESS) {
            throw new RuntimeException("Vulkan error in " + operation + ": " + vkResultToString(result));
        }
    }

    /**
     * Convert a VkResult code to a human-readable string.
     */
    public static String vkResultToString(int result) {
        return switch (result) {
            case VK12.VK_SUCCESS -> "VK_SUCCESS";
            case VK12.VK_NOT_READY -> "VK_NOT_READY";
            case VK12.VK_TIMEOUT -> "VK_TIMEOUT";
            case VK12.VK_EVENT_SET -> "VK_EVENT_SET";
            case VK12.VK_EVENT_RESET -> "VK_EVENT_RESET";
            case VK12.VK_INCOMPLETE -> "VK_INCOMPLETE";
            case VK12.VK_ERROR_OUT_OF_HOST_MEMORY -> "VK_ERROR_OUT_OF_HOST_MEMORY";
            case VK12.VK_ERROR_OUT_OF_DEVICE_MEMORY -> "VK_ERROR_OUT_OF_DEVICE_MEMORY";
            case VK12.VK_ERROR_INITIALIZATION_FAILED -> "VK_ERROR_INITIALIZATION_FAILED";
            case VK12.VK_ERROR_DEVICE_LOST -> "VK_ERROR_DEVICE_LOST";
            case VK12.VK_ERROR_MEMORY_MAP_FAILED -> "VK_ERROR_MEMORY_MAP_FAILED";
            case VK12.VK_ERROR_LAYER_NOT_PRESENT -> "VK_ERROR_LAYER_NOT_PRESENT";
            case VK12.VK_ERROR_EXTENSION_NOT_PRESENT -> "VK_ERROR_EXTENSION_NOT_PRESENT";
            case VK12.VK_ERROR_FEATURE_NOT_PRESENT -> "VK_ERROR_FEATURE_NOT_PRESENT";
            case VK12.VK_ERROR_INCOMPATIBLE_DRIVER -> "VK_ERROR_INCOMPATIBLE_DRIVER";
            case VK12.VK_ERROR_TOO_MANY_OBJECTS -> "VK_ERROR_TOO_MANY_OBJECTS";
            case VK12.VK_ERROR_FORMAT_NOT_SUPPORTED -> "VK_ERROR_FORMAT_NOT_SUPPORTED";
            case VK12.VK_ERROR_FRAGMENTED_POOL -> "VK_ERROR_FRAGMENTED_POOL";
            case KHRSurface.VK_ERROR_SURFACE_LOST_KHR -> "VK_ERROR_SURFACE_LOST_KHR";
            case KHRSwapchain.VK_ERROR_OUT_OF_DATE_KHR -> "VK_ERROR_OUT_OF_DATE_KHR";
            case KHRSwapchain.VK_SUBOPTIMAL_KHR -> "VK_SUBOPTIMAL_KHR";
            default -> "VK_UNKNOWN_ERROR(" + result + ")";
        };
    }

    /**
     * Find a suitable memory type index.
     * @param typeFilter bitmask of acceptable memory types
     * @param properties required memory properties
     * @param memoryProperties physical device memory properties
     * @return memory type index, or -1 if not found
     */
    public static int findMemoryType(int typeFilter, int properties,
                                     org.lwjgl.vulkan.VkPhysicalDeviceMemoryProperties memoryProperties) {
        for (int i = 0; i < memoryProperties.memoryTypeCount(); i++) {
            if ((typeFilter & (1 << i)) != 0 &&
                    (memoryProperties.memoryTypes(i).propertyFlags() & properties) == properties) {
                return i;
            }
        }
        return -1;
    }
}
