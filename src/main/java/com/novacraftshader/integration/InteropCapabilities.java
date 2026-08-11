package com.novacraftshader.integration;

import com.novacraftshader.core.PhysicalDeviceInfo;
import com.novacraftshader.core.VulkanContext;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;

/**
 * Whether Vulkan and OpenGL can be made to share memory on this machine.
 *
 * <p>Sharing an allocation between the two would remove both copies the bridge
 * currently makes. It needs matching halves: Vulkan must be able to export the
 * memory, and OpenGL must be able to import it. Either half missing means the
 * copy stays.
 *
 * <p>Both halves are asked of the running drivers rather than inferred from the
 * operating system, because the answer varies by driver as much as by platform.
 * Must be queried on the render thread, where the OpenGL context lives.
 */
public final class InteropCapabilities {

    private static final Logger LOGGER = LoggerFactory.getLogger(InteropCapabilities.class);

    private InteropCapabilities() {}

    /**
     * What each side can do, and what that adds up to.
     *
     * @param glVersion            the OpenGL version string
     * @param glRenderer           the OpenGL renderer string
     * @param glMemoryObject       whether GL can import external memory
     * @param glMemoryObjectFd     whether it can import a POSIX file descriptor
     * @param glMemoryObjectWin32  whether it can import a Win32 handle
     * @param glSemaphore          whether GL can import external semaphores
     * @param vulkanExternalMemory whether Vulkan can export memory at all
     * @param vulkanHandleTypes    the export mechanisms Vulkan offers here
     * @param zeroCopyPossible     whether the two halves meet
     * @param reason               why, in terms a reader can act on
     */
    public record Report(
            String glVersion,
            String glRenderer,
            boolean glMemoryObject,
            boolean glMemoryObjectFd,
            boolean glMemoryObjectWin32,
            boolean glSemaphore,
            boolean vulkanExternalMemory,
            List<String> vulkanHandleTypes,
            boolean zeroCopyPossible,
            String reason
    ) {
    }

    /** Query both sides. Must run on the render thread. */
    public static Report query(VulkanContext context) {
        var caps = GL.getCapabilities();
        String version = GL11.glGetString(GL11.GL_VERSION);
        String renderer = GL11.glGetString(GL11.GL_RENDERER);

        List<String> handleTypes = new ArrayList<>();
        boolean vulkanExternal = false;

        PhysicalDeviceInfo device = context == null ? null : context.selectedDevice();
        if (device != null) {
            vulkanExternal = device.hasExtension("VK_KHR_external_memory");
            if (device.hasExtension("VK_KHR_external_memory_fd")) {
                handleTypes.add("VK_KHR_external_memory_fd");
            }
            if (device.hasExtension("VK_KHR_external_memory_win32")) {
                handleTypes.add("VK_KHR_external_memory_win32");
            }
            if (device.hasExtension("VK_EXT_metal_objects")) {
                handleTypes.add("VK_EXT_metal_objects");
            }
        }

        boolean glImport = caps.GL_EXT_memory_object;
        boolean possible = vulkanExternal && glImport && matchingHandleType(caps, handleTypes);

        String reason = explain(caps, glImport, vulkanExternal, handleTypes, version, renderer);
        LOGGER.info("Vulkan/OpenGL interop: {}", reason);

        return new Report(version, renderer, glImport,
                caps.GL_EXT_memory_object_fd, caps.GL_EXT_memory_object_win32,
                caps.GL_EXT_semaphore, vulkanExternal, handleTypes, possible, reason);
    }

    /**
     * Whether a handle type Vulkan can export is one OpenGL can import.
     *
     * <p>Having both halves is not enough on its own: an implementation that
     * exports a Metal object and one that imports a file descriptor do not
     * meet.
     */
    private static boolean matchingHandleType(org.lwjgl.opengl.GLCapabilities caps,
                                              List<String> handleTypes) {
        if (handleTypes.contains("VK_KHR_external_memory_fd") && caps.GL_EXT_memory_object_fd) {
            return true;
        }
        return handleTypes.contains("VK_KHR_external_memory_win32")
                && caps.GL_EXT_memory_object_win32;
    }

    private static String explain(org.lwjgl.opengl.GLCapabilities caps, boolean glImport,
                                  boolean vulkanExternal, List<String> handleTypes,
                                  String version, String renderer) {
        if (!vulkanExternal) {
            return "Vulkan here cannot export memory (no VK_KHR_external_memory), "
                    + "so the copy through host memory is the only route.";
        }
        if (!glImport) {
            return "OpenGL here cannot import external memory (no GL_EXT_memory_object). "
                    + "Reported as " + version + " on " + renderer + ". Apple's OpenGL is "
                    + "frozen at 4.1 and never gained the extension, so on macOS the copy "
                    + "through host memory is the only route until Minecraft itself is drawn "
                    + "with Vulkan.";
        }
        if (handleTypes.isEmpty()) {
            return "Vulkan can export memory but offers no handle type this build knows "
                    + "how to use.";
        }
        if (!matchingHandleType(caps, handleTypes)) {
            return "Vulkan exports " + handleTypes + " but OpenGL imports "
                    + (caps.GL_EXT_memory_object_fd ? "file descriptors" : "")
                    + (caps.GL_EXT_memory_object_win32 ? " Win32 handles" : "")
                    + ", and the two do not meet.";
        }
        return "Both sides can share memory using " + handleTypes
                + "; the copy through host memory can be removed here.";
    }
}
