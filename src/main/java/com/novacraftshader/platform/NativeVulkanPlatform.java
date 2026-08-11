package com.novacraftshader.platform;

import java.util.List;

/**
 * Native Vulkan through the system loader: Windows and Linux.
 *
 * <p>The loader is expected to come from the graphics driver, so nothing is
 * bundled. If it is missing or broken, that is reported and the game keeps
 * running on OpenGL.
 *
 * <p>Wayland and X11 are distinguished by which surface extension the loader
 * actually reports, not by reading environment variables. A Wayland-only
 * session simply never sees the X11 extensions in its enumeration.
 */
final class NativeVulkanPlatform extends AbstractVulkanPlatform {

    @Override
    public String name() {
        return "native-vulkan";
    }

    @Override
    public String validationLayerHint() {
        return "Install the layer: on Debian and Ubuntu the package is "
                + "vulkan-validationlayers, on Fedora vulkan-validation-layers, "
                + "and on Windows it comes with the LunarG Vulkan SDK.";
    }

    @Override
    protected String libraryDescription() {
        return "System Vulkan loader supplied by the graphics driver";
    }

    @Override
    protected boolean bundledWithMod() {
        return false;
    }

    @Override
    protected List<String> fallbackLibraries() {
        // LWJGL's default order covers vulkan-1 on Windows and libvulkan.so.1
        // on Linux. libvulkan.so is the unversioned development symlink, which
        // some distributions ship on its own.
        return List.of("libvulkan.so");
    }

    @Override
    protected List<String> surfaceExtensionCandidates() {
        return List.of(
                "VK_KHR_win32_surface",
                "VK_KHR_wayland_surface",
                "VK_KHR_xcb_surface",
                "VK_KHR_xlib_surface",
                // A surface with no window behind it. Presentation goes
                // nowhere, which is exactly what a headless test wants: the
                // swapchain, its images, acquisition, presentation and
                // recreation all behave normally with no display to attach to.
                "VK_EXT_headless_surface");
    }
}
