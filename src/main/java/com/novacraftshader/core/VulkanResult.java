package com.novacraftshader.core;

import org.lwjgl.vulkan.KHRSurface;
import org.lwjgl.vulkan.KHRSwapchain;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VK13;

/**
 * Turns {@code VkResult} codes into names, and into text a user can act on.
 *
 * <p>Reporting a bare numeric code leaves nothing to do about it. The
 * explanations here name the likely cause, which is what the project plan
 * section 14 asks user-facing errors to carry.
 */
public final class VulkanResult {

    private VulkanResult() {}

    /** Whether a call succeeded. {@code VK_SUCCESS} only; not the other non-error codes. */
    public static boolean isSuccess(int result) {
        return result == VK10.VK_SUCCESS;
    }

    /** The {@code VK_*} name for a result code. */
    public static String name(int result) {
        return switch (result) {
            case VK10.VK_SUCCESS -> "VK_SUCCESS";
            case VK10.VK_NOT_READY -> "VK_NOT_READY";
            case VK10.VK_TIMEOUT -> "VK_TIMEOUT";
            case VK10.VK_EVENT_SET -> "VK_EVENT_SET";
            case VK10.VK_EVENT_RESET -> "VK_EVENT_RESET";
            case VK10.VK_INCOMPLETE -> "VK_INCOMPLETE";
            case VK10.VK_ERROR_OUT_OF_HOST_MEMORY -> "VK_ERROR_OUT_OF_HOST_MEMORY";
            case VK10.VK_ERROR_OUT_OF_DEVICE_MEMORY -> "VK_ERROR_OUT_OF_DEVICE_MEMORY";
            case VK10.VK_ERROR_INITIALIZATION_FAILED -> "VK_ERROR_INITIALIZATION_FAILED";
            case VK10.VK_ERROR_DEVICE_LOST -> "VK_ERROR_DEVICE_LOST";
            case VK10.VK_ERROR_MEMORY_MAP_FAILED -> "VK_ERROR_MEMORY_MAP_FAILED";
            case VK10.VK_ERROR_LAYER_NOT_PRESENT -> "VK_ERROR_LAYER_NOT_PRESENT";
            case VK10.VK_ERROR_EXTENSION_NOT_PRESENT -> "VK_ERROR_EXTENSION_NOT_PRESENT";
            case VK10.VK_ERROR_FEATURE_NOT_PRESENT -> "VK_ERROR_FEATURE_NOT_PRESENT";
            case VK10.VK_ERROR_INCOMPATIBLE_DRIVER -> "VK_ERROR_INCOMPATIBLE_DRIVER";
            case VK10.VK_ERROR_TOO_MANY_OBJECTS -> "VK_ERROR_TOO_MANY_OBJECTS";
            case VK10.VK_ERROR_FORMAT_NOT_SUPPORTED -> "VK_ERROR_FORMAT_NOT_SUPPORTED";
            case VK10.VK_ERROR_FRAGMENTED_POOL -> "VK_ERROR_FRAGMENTED_POOL";
            case VK10.VK_ERROR_UNKNOWN -> "VK_ERROR_UNKNOWN";
            case VK11.VK_ERROR_OUT_OF_POOL_MEMORY -> "VK_ERROR_OUT_OF_POOL_MEMORY";
            case VK11.VK_ERROR_INVALID_EXTERNAL_HANDLE -> "VK_ERROR_INVALID_EXTERNAL_HANDLE";
            case VK12.VK_ERROR_FRAGMENTATION -> "VK_ERROR_FRAGMENTATION";
            case VK12.VK_ERROR_INVALID_OPAQUE_CAPTURE_ADDRESS ->
                    "VK_ERROR_INVALID_OPAQUE_CAPTURE_ADDRESS";
            case VK13.VK_PIPELINE_COMPILE_REQUIRED -> "VK_PIPELINE_COMPILE_REQUIRED";
            case KHRSurface.VK_ERROR_SURFACE_LOST_KHR -> "VK_ERROR_SURFACE_LOST_KHR";
            case KHRSurface.VK_ERROR_NATIVE_WINDOW_IN_USE_KHR ->
                    "VK_ERROR_NATIVE_WINDOW_IN_USE_KHR";
            case KHRSwapchain.VK_SUBOPTIMAL_KHR -> "VK_SUBOPTIMAL_KHR";
            case KHRSwapchain.VK_ERROR_OUT_OF_DATE_KHR -> "VK_ERROR_OUT_OF_DATE_KHR";
            default -> "VK_UNKNOWN(" + result + ")";
        };
    }

    /** What a failing result usually means, and what to do about it. */
    public static String explain(int result) {
        return switch (result) {
            case VK10.VK_ERROR_INCOMPATIBLE_DRIVER ->
                    "The installed driver does not support the requested Vulkan version, "
                            + "or on macOS the portability enumeration flag was set without "
                            + "its extension being enabled.";
            case VK10.VK_ERROR_EXTENSION_NOT_PRESENT ->
                    "An extension was requested that the implementation does not report. "
                            + "This is a bug in NovaCraftShader: extensions must be filtered "
                            + "against the enumeration before being requested.";
            case VK10.VK_ERROR_LAYER_NOT_PRESENT ->
                    "A layer was requested that is not installed. Validation Layers come "
                            + "from the LunarG Vulkan SDK and are unavailable when MoltenVK "
                            + "is loaded directly as an ICD.";
            case VK10.VK_ERROR_FEATURE_NOT_PRESENT ->
                    "A device feature was requested that this GPU does not support. "
                            + "Features must be checked against vkGetPhysicalDeviceFeatures "
                            + "before being enabled.";
            case VK10.VK_ERROR_INITIALIZATION_FAILED ->
                    "The implementation could not initialize. On macOS this usually means "
                            + "MoltenVK loaded but Metal is unavailable to this process.";
            case VK10.VK_ERROR_DEVICE_LOST ->
                    "The GPU stopped responding. Work in flight is lost and the device must "
                            + "be recreated.";
            case VK10.VK_ERROR_OUT_OF_HOST_MEMORY -> "The process ran out of system memory.";
            case VK10.VK_ERROR_OUT_OF_DEVICE_MEMORY -> "The GPU ran out of memory.";
            default -> "";
        };
    }

    /** A one-line description combining the name and, when known, the cause. */
    public static String describe(int result) {
        String explanation = explain(result);
        return explanation.isEmpty() ? name(result) : name(result) + " - " + explanation;
    }
}
