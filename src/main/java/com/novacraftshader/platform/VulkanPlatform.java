package com.novacraftshader.platform;

import java.util.Set;

/**
 * The only place operating-system differences are allowed to live.
 *
 * <p>Per the project plan section 2, everything above this interface -- device
 * selection, buffers, images, descriptors, pipelines -- is shared code that
 * runs unchanged on native Vulkan and on MoltenVK. A platform is limited to
 * instance creation, portability, feature detection, and locating the native
 * library.
 *
 * <p>Implementations must not throw from any method. A machine with no working
 * Vulkan is an expected outcome, reported through {@link #detectCapabilities()},
 * not an error that stops Minecraft from launching.
 */
public interface VulkanPlatform {

    /**
     * The Khronos validation layer.
     *
     * <p>Layers are hosted by the Vulkan loader, so this is absent whenever
     * MoltenVK is loaded directly as an ICD -- which is the default on macOS.
     */
    String VALIDATION_LAYER = "VK_LAYER_KHRONOS_validation";

    /** Short identifier used in logs and the capability report. */
    String name();

    /**
     * How to obtain the validation layer on this platform.
     *
     * <p>Platform-specific because the answer genuinely differs, and a wrong
     * answer wastes someone's afternoon. Telling a Windows user that their
     * layer is missing because MoltenVK is an ICD is worse than saying nothing.
     */
    String validationLayerHint();

    /**
     * Whether a Vulkan implementation loaded and can be queried.
     *
     * <p>Answered by actually loading the library, not by inspecting
     * {@code os.name}.
     */
    boolean isAvailable();

    /**
     * Instance extensions without which there is no point creating an instance.
     *
     * <p>Kept deliberately small. Compute needs no surface and no swapchain, so
     * presentation extensions belong in {@link #optionalInstanceExtensions()}
     * and must never gate startup.
     */
    Set<String> requiredInstanceExtensions();

    /**
     * Instance extensions to enable when the implementation reports them.
     *
     * <p>Already filtered against what {@link #detectCapabilities()} found, so
     * the caller can pass the result straight to {@code vkCreateInstance}
     * without risking {@code VK_ERROR_EXTENSION_NOT_PRESENT}.
     */
    Set<String> optionalInstanceExtensions();

    /**
     * Flags for {@code VkInstanceCreateInfo}.
     *
     * <p>On macOS this carries the portability enumeration bit, but only when
     * the matching extension was actually found.
     */
    int instanceCreateFlags();

    /** Where the Vulkan implementation was looked for, and what was found. */
    NativeLibraryPlan nativeLibraries();

    /**
     * Load the Vulkan implementation and enumerate instance-level capabilities.
     *
     * <p>Cached: repeated calls return the first result. Never throws.
     */
    PlatformCapabilities detectCapabilities();
}
