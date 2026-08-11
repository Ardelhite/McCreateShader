package com.novacraftshader.core;

import com.novacraftshader.capability.FeatureState;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRDynamicRendering;
import org.lwjgl.vulkan.KHRPortabilitySubset;
import org.lwjgl.vulkan.KHRSwapchain;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK13;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkDeviceCreateInfo;
import org.lwjgl.vulkan.VkDeviceQueueCreateInfo;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceFeatures;
import org.lwjgl.vulkan.VkPhysicalDeviceMemoryProperties;
import org.lwjgl.vulkan.VkQueue;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A logical device and its compute queue.
 *
 * <p>Two rules govern what gets enabled here, both of them lessons from the
 * Forge implementation this replaces:
 *
 * <ul>
 *   <li>Queue family indices come from the device that was actually selected.
 *       The old code resolved them as a side effect of scoring every candidate,
 *       so on a machine with two GPUs it created the device with the other
 *       one's indices.</li>
 *   <li>No feature is requested without first confirming the device reports it.
 *       The old code enabled multiDrawIndirect and bufferDeviceAddress
 *       unconditionally, which is a {@code VK_ERROR_FEATURE_NOT_PRESENT} on any
 *       implementation that withholds them.</li>
 * </ul>
 */
public final class LogicalDevice implements AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(LogicalDevice.class);

    /**
     * Features worth having for compute if the device offers them. Nothing here
     * is required: the sample shaders run without any of it.
     */
    private static final List<String> OPTIONAL_FEATURES = List.of("shaderInt64", "shaderInt16");

    private final FeatureState state;
    private final String detail;
    private final VkDevice device;
    private final VkQueue computeQueue;
    private final int computeQueueFamily;
    private final boolean dedicatedComputeQueue;
    private final Map<String, Boolean> grantedFeatures;
    private final List<String> enabledExtensions;
    private final VkPhysicalDeviceMemoryProperties memoryProperties;
    private final PhysicalDeviceInfo info;

    /** Guards the compute queue, which Vulkan requires callers to synchronize. */
    private final Object queueLock = new Object();

    /**
     * Why the device was lost, or null while it is healthy.
     *
     * <p>A lost device does not recover. Every subsequent call returns
     * VK_ERROR_DEVICE_LOST, so remembering it lets the layers above answer
     * immediately and consistently instead of each one rediscovering it and
     * reporting something different.
     */
    private volatile String lostReason;

    private LogicalDevice(FeatureState state,
                          String detail,
                          VkDevice device,
                          VkQueue computeQueue,
                          int computeQueueFamily,
                          boolean dedicatedComputeQueue,
                          Map<String, Boolean> grantedFeatures,
                          List<String> enabledExtensions,
                          VkPhysicalDeviceMemoryProperties memoryProperties,
                          PhysicalDeviceInfo info) {
        this.state = state;
        this.detail = detail;
        this.device = device;
        this.computeQueue = computeQueue;
        this.computeQueueFamily = computeQueueFamily;
        this.dedicatedComputeQueue = dedicatedComputeQueue;
        this.grantedFeatures = Map.copyOf(grantedFeatures);
        this.enabledExtensions = List.copyOf(enabledExtensions);
        this.memoryProperties = memoryProperties;
        this.info = info;
    }

    /**
     * Create a device with a compute queue.
     *
     * @param handle the physical device that was selected
     * @param info   its enumerated capabilities
     */
    public static LogicalDevice create(VkPhysicalDevice handle, PhysicalDeviceInfo info) {
        PhysicalDeviceInfo.QueueFamily family = chooseComputeFamily(info);
        if (family == null) {
            return failed("Device '" + info.name() + "' has no queue family with the compute bit.");
        }
        boolean dedicated = !family.supportsGraphics();

        try (MemoryStack stack = MemoryStack.stackPush()) {
            FloatBuffer priorities = stack.floats(1.0f);
            VkDeviceQueueCreateInfo.Buffer queues = VkDeviceQueueCreateInfo.calloc(1, stack);
            queues.get(0)
                    .sType(VK10.VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO)
                    .queueFamilyIndex(family.index())
                    .pQueuePriorities(priorities);

            Map<String, Boolean> granted = new LinkedHashMap<>();
            VkPhysicalDeviceFeatures features = negotiate(info, stack, granted);
            List<String> extensions = deviceExtensions(info);

            VkDeviceCreateInfo createInfo = VkDeviceCreateInfo.calloc(stack)
                    .sType(VK10.VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO)
                    .pQueueCreateInfos(queues)
                    .pEnabledFeatures(features)
                    .ppEnabledExtensionNames(utf8List(stack, extensions));

            // Enabling the extension is not enough; the feature it introduces
            // has to be switched on as well, or every vkCmdBeginRendering is a
            // validation error.
            boolean dynamicRendering = RenderTarget.supportsDynamicRendering(info);
            granted.put("dynamicRendering", dynamicRendering);
            if (dynamicRendering) {
                var dynamicRenderingFeatures =
                        org.lwjgl.vulkan.VkPhysicalDeviceDynamicRenderingFeatures.calloc(stack)
                                .sType(VK13.VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_DYNAMIC_RENDERING_FEATURES)
                                .dynamicRendering(true);
                createInfo.pNext(dynamicRenderingFeatures.address());
            }

            PointerBuffer pDevice = stack.mallocPointer(1);
            int result = VK10.vkCreateDevice(handle, createInfo, null, pDevice);
            if (result != VK10.VK_SUCCESS) {
                return failed("vkCreateDevice returned " + VulkanResult.describe(result)
                        + " Requested extensions: " + extensions
                        + ", requested features: " + granted + ".");
            }

            VkDevice device = new VkDevice(pDevice.get(0), handle, createInfo);

            PointerBuffer pQueue = stack.mallocPointer(1);
            VK10.vkGetDeviceQueue(device, family.index(), 0, pQueue);
            VkQueue queue = new VkQueue(pQueue.get(0), device);

            // Kept outside the stack: the allocator consults it for the life of
            // the device, long after this frame is gone.
            VkPhysicalDeviceMemoryProperties memory = VkPhysicalDeviceMemoryProperties.calloc();
            VK10.vkGetPhysicalDeviceMemoryProperties(handle, memory);

            LOGGER.info("Compute device ready on '{}' (queue family {}{}, {} extensions)",
                    info.name(), family.index(),
                    dedicated ? ", dedicated compute" : ", shared with graphics",
                    extensions.size());

            return new LogicalDevice(FeatureState.ENABLED,
                    "Device created on " + info.name(),
                    device, queue, family.index(), dedicated,
                    granted, extensions, memory, info);
        }
    }

    // ---- accessors ----

    public boolean isUsable() {
        return device != null && state.isUsable() && lostReason == null;
    }

    public FeatureState state() {
        return state;
    }

    public String detail() {
        return detail;
    }

    public VkDevice device() {
        return device;
    }

    public VkQueue computeQueue() {
        return computeQueue;
    }

    /**
     * Submit work to the compute queue.
     *
     * <p>Serialized, because {@code vkQueueSubmit} requires the queue to be
     * externally synchronized and this device is shared by every session. Two
     * mods each holding their own session would otherwise be submitting to the
     * same queue from different threads, which is undefined behaviour that
     * happens to work most of the time.
     *
     * @param submitInfo the submission
     * @param fence      a fence to signal on completion, or {@code VK_NULL_HANDLE}
     * @return the {@code VkResult}
     */
    public int submitToComputeQueue(org.lwjgl.vulkan.VkSubmitInfo submitInfo, long fence) {
        int result;
        synchronized (queueLock) {
            result = VK10.vkQueueSubmit(computeQueue, submitInfo, fence);
        }
        if (result == VK10.VK_ERROR_DEVICE_LOST) {
            markLost("vkQueueSubmit reported the device as lost");
        }
        return result;
    }

    /**
     * Present through the compute queue.
     *
     * <p>Behind the same lock as submission: {@code vkQueuePresentKHR} needs
     * the queue externally synchronized just as {@code vkQueueSubmit} does, and
     * they share one.
     */
    public int presentToComputeQueue(org.lwjgl.vulkan.VkPresentInfoKHR presentInfo) {
        int result;
        synchronized (queueLock) {
            result = org.lwjgl.vulkan.KHRSwapchain.vkQueuePresentKHR(computeQueue, presentInfo);
        }
        if (result == VK10.VK_ERROR_DEVICE_LOST) {
            markLost("vkQueuePresentKHR reported the device as lost");
        }
        return result;
    }

    /**
     * Record that the device has stopped responding.
     *
     * <p>Called when Vulkan reports it, and when a fence wait times out --
     * a GPU that never signals is lost in every way that matters, whether or
     * not the driver has admitted it yet.
     */
    public void markLost(String reason) {
        if (lostReason == null) {
            lostReason = reason;
            LOGGER.error("Device '{}' lost: {}. Compute is unavailable for the rest of "
                    + "this session; the game continues without it.", info.name(), reason);
        }
    }

    /** Whether the device has been lost. */
    public boolean isLost() {
        return lostReason != null;
    }

    /** Why it was lost, or null while it is healthy. */
    public String lostReason() {
        return lostReason;
    }

    public int computeQueueFamily() {
        return computeQueueFamily;
    }

    /** Whether the compute queue is separate from graphics. */
    public boolean hasDedicatedComputeQueue() {
        return dedicatedComputeQueue;
    }

    /** Optional features that were requested, and whether each was granted. */
    public Map<String, Boolean> grantedFeatures() {
        return grantedFeatures;
    }

    public List<String> enabledExtensions() {
        return enabledExtensions;
    }

    public VkPhysicalDeviceMemoryProperties memoryProperties() {
        return memoryProperties;
    }

    /** Capabilities of the physical device behind this one. */
    public PhysicalDeviceInfo info() {
        return info;
    }

    @Override
    public void close() {
        if (device != null) {
            // Everything submitted must finish before the device goes away.
            // This is one of the few places a full wait is the right tool.
            VK10.vkDeviceWaitIdle(device);
            VK10.vkDestroyDevice(device, null);
        }
        if (memoryProperties != null) {
            memoryProperties.free();
        }
    }

    // ---- creation helpers ----

    /**
     * Pick a queue family for compute.
     *
     * <p>A family that does compute but not graphics is preferred: it usually
     * maps to a hardware queue that can run alongside rendering rather than
     * competing with it.
     */
    private static PhysicalDeviceInfo.QueueFamily chooseComputeFamily(PhysicalDeviceInfo info) {
        PhysicalDeviceInfo.QueueFamily fallback = null;
        for (PhysicalDeviceInfo.QueueFamily family : info.queueFamilies()) {
            if (!family.supportsCompute()) {
                continue;
            }
            if (!family.supportsGraphics()) {
                return family;
            }
            if (fallback == null) {
                fallback = family;
            }
        }
        return fallback;
    }

    /**
     * Enable only the optional features this device actually reports.
     *
     * @param granted filled in with what was asked for and what was available
     */
    private static VkPhysicalDeviceFeatures negotiate(PhysicalDeviceInfo info,
                                                      MemoryStack stack,
                                                      Map<String, Boolean> granted) {
        VkPhysicalDeviceFeatures features = VkPhysicalDeviceFeatures.calloc(stack);
        for (String name : OPTIONAL_FEATURES) {
            boolean supported = Boolean.TRUE.equals(info.features().get(name));
            granted.put(name, supported);
            if (!supported) {
                continue;
            }
            switch (name) {
                case "shaderInt64" -> features.shaderInt64(true);
                case "shaderInt16" -> features.shaderInt16(true);
                default -> throw new IllegalStateException("Unhandled feature " + name);
            }
        }
        return features;
    }

    /**
     * Device extensions to enable.
     *
     * <p>{@code VK_KHR_portability_subset} is not optional: the specification
     * requires it to be enabled whenever the device reports it, which is always
     * the case on MoltenVK.
     */
    private static List<String> deviceExtensions(PhysicalDeviceInfo info) {
        List<String> extensions = new ArrayList<>();
        if (info.hasExtension(KHRPortabilitySubset.VK_KHR_PORTABILITY_SUBSET_EXTENSION_NAME)) {
            extensions.add(KHRPortabilitySubset.VK_KHR_PORTABILITY_SUBSET_EXTENSION_NAME);
        }
        // Presentation. Enabled whenever the device offers it, because whether
        // a surface will be wanted is not known when the device is created.
        if (info.hasExtension(KHRSwapchain.VK_KHR_SWAPCHAIN_EXTENSION_NAME)) {
            extensions.add(KHRSwapchain.VK_KHR_SWAPCHAIN_EXTENSION_NAME);
        }
        // Dynamic rendering removes the need for render pass and framebuffer
        // objects. Core from Vulkan 1.3, so only named explicitly when the
        // device reports it as an extension on an older version.
        if (!info.apiVersion().isAtLeast(1, 3)
                && info.hasExtension(
                        KHRDynamicRendering.VK_KHR_DYNAMIC_RENDERING_EXTENSION_NAME)) {
            extensions.add(KHRDynamicRendering.VK_KHR_DYNAMIC_RENDERING_EXTENSION_NAME);
        }
        return extensions;
    }

    private static LogicalDevice failed(String detail) {
        return new LogicalDevice(FeatureState.FAILED, detail, null, null, -1, false,
                Map.of(), List.of(), null, null);
    }

    private static PointerBuffer utf8List(MemoryStack stack, List<String> values) {
        if (values.isEmpty()) {
            return null;
        }
        PointerBuffer buffer = stack.mallocPointer(values.size());
        for (String value : values) {
            buffer.put(stack.UTF8(value));
        }
        return buffer.flip();
    }
}
