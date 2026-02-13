package com.novacraft.client.render.backend.vulkan;

import com.mojang.logging.LogUtils;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;
import org.slf4j.Logger;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.List;

import static com.novacraft.client.render.backend.vulkan.VulkanUtil.vkCheck;

/**
 * Manages physical device selection and logical device creation.
 */
public final class VulkanDevice {

    private static final Logger LOGGER = LogUtils.getLogger();

    private VkPhysicalDevice physicalDevice;
    private VkDevice device;
    private VkPhysicalDeviceProperties deviceProperties;
    private VkPhysicalDeviceMemoryProperties memoryProperties;
    private int graphicsQueueFamily = -1;
    private int presentQueueFamily = -1;
    private VkQueue graphicsQueue;
    private VkQueue presentQueue;

    public void selectPhysicalDevice(VkInstance instance) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer deviceCount = stack.mallocInt(1);
            vkCheck(VK12.vkEnumeratePhysicalDevices(instance, deviceCount, null),
                    "vkEnumeratePhysicalDevices");

            if (deviceCount.get(0) == 0) {
                throw new RuntimeException("No Vulkan-capable GPU found");
            }

            PointerBuffer pDevices = stack.mallocPointer(deviceCount.get(0));
            vkCheck(VK12.vkEnumeratePhysicalDevices(instance, deviceCount, pDevices),
                    "vkEnumeratePhysicalDevices");

            // Score and select best device
            VkPhysicalDevice bestDevice = null;
            int bestScore = -1;

            for (int i = 0; i < deviceCount.get(0); i++) {
                VkPhysicalDevice candidate = new VkPhysicalDevice(pDevices.get(i), instance);
                int score = scoreDevice(candidate, stack);
                if (score > bestScore) {
                    bestScore = score;
                    bestDevice = candidate;
                }
            }

            if (bestDevice == null || bestScore < 0) {
                throw new RuntimeException("No suitable Vulkan GPU found");
            }

            physicalDevice = bestDevice;

            // Cache properties
            deviceProperties = VkPhysicalDeviceProperties.calloc();
            VK12.vkGetPhysicalDeviceProperties(physicalDevice, deviceProperties);
            memoryProperties = VkPhysicalDeviceMemoryProperties.calloc();
            VK12.vkGetPhysicalDeviceMemoryProperties(physicalDevice, memoryProperties);

            LOGGER.info("Selected Vulkan device: {} (type: {})",
                    deviceProperties.deviceNameString(),
                    deviceTypeString(deviceProperties.deviceType()));
        }
    }

    private int scoreDevice(VkPhysicalDevice device, MemoryStack stack) {
        VkPhysicalDeviceProperties props = VkPhysicalDeviceProperties.calloc(stack);
        VK12.vkGetPhysicalDeviceProperties(device, props);

        // Check queue families
        if (!findQueueFamilies(device, stack)) {
            return -1;
        }

        // Check required extensions
        if (!hasRequiredExtensions(device, stack)) {
            return -1;
        }

        int score = 0;
        if (props.deviceType() == VK12.VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU) {
            score += 1000;
        } else if (props.deviceType() == VK12.VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU) {
            score += 100;
        }

        // Higher VRAM is better
        score += props.limits().maxImageDimension2D() / 1024;

        return score;
    }

    private boolean findQueueFamilies(VkPhysicalDevice device, MemoryStack stack) {
        IntBuffer queueFamilyCount = stack.mallocInt(1);
        VK12.vkGetPhysicalDeviceQueueFamilyProperties(device, queueFamilyCount, null);

        VkQueueFamilyProperties.Buffer queueFamilies =
                VkQueueFamilyProperties.calloc(queueFamilyCount.get(0), stack);
        VK12.vkGetPhysicalDeviceQueueFamilyProperties(device, queueFamilyCount, queueFamilies);

        int gfx = -1;
        int present = -1;

        for (int i = 0; i < queueFamilyCount.get(0); i++) {
            if ((queueFamilies.get(i).queueFlags() & VK12.VK_QUEUE_GRAPHICS_BIT) != 0) {
                gfx = i;
                // Prefer a queue family that supports both graphics and present
                present = i;
                break;
            }
        }

        if (gfx >= 0) {
            graphicsQueueFamily = gfx;
            presentQueueFamily = present;
            return true;
        }
        return false;
    }

    private boolean hasRequiredExtensions(VkPhysicalDevice device, MemoryStack stack) {
        IntBuffer extCount = stack.mallocInt(1);
        VK12.vkEnumerateDeviceExtensionProperties(device, (String) null, extCount, null);

        VkExtensionProperties.Buffer extensions = VkExtensionProperties.calloc(extCount.get(0), stack);
        VK12.vkEnumerateDeviceExtensionProperties(device, (String) null, extCount, extensions);

        boolean hasSwapchain = false;
        for (int i = 0; i < extCount.get(0); i++) {
            if (KHRSwapchain.VK_KHR_SWAPCHAIN_EXTENSION_NAME.equals(extensions.get(i).extensionNameString())) {
                hasSwapchain = true;
                break;
            }
        }
        return hasSwapchain;
    }

    public void createLogicalDevice() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            // Queue create infos
            FloatBuffer priority = stack.floats(1.0f);

            // Unique queue families
            int[] uniqueFamilies;
            if (graphicsQueueFamily == presentQueueFamily) {
                uniqueFamilies = new int[]{graphicsQueueFamily};
            } else {
                uniqueFamilies = new int[]{graphicsQueueFamily, presentQueueFamily};
            }

            VkDeviceQueueCreateInfo.Buffer queueCreateInfos =
                    VkDeviceQueueCreateInfo.calloc(uniqueFamilies.length, stack);
            for (int i = 0; i < uniqueFamilies.length; i++) {
                queueCreateInfos.get(i)
                        .sType(VK12.VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO)
                        .queueFamilyIndex(uniqueFamilies[i])
                        .pQueuePriorities(priority);
            }

            // Device features
            VkPhysicalDeviceFeatures features = VkPhysicalDeviceFeatures.calloc(stack)
                    .samplerAnisotropy(true)
                    .multiDrawIndirect(true);

            // Required extensions
            List<String> extensions = new ArrayList<>();
            extensions.add(KHRSwapchain.VK_KHR_SWAPCHAIN_EXTENSION_NAME);
            if (MoltenVKSupport.isPortabilitySubsetRequired()) {
                extensions.add(MoltenVKSupport.VK_KHR_PORTABILITY_SUBSET);
            }

            PointerBuffer ppExtensions = stack.mallocPointer(extensions.size());
            for (String ext : extensions) {
                ppExtensions.put(stack.UTF8(ext));
            }
            ppExtensions.flip();

            // Vulkan 1.2 features
            VkPhysicalDeviceVulkan12Features vulkan12Features =
                    VkPhysicalDeviceVulkan12Features.calloc(stack)
                            .sType(VK12.VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_2_FEATURES)
                            .bufferDeviceAddress(true)
                            .descriptorIndexing(true);

            // Create logical device
            VkDeviceCreateInfo createInfo = VkDeviceCreateInfo.calloc(stack)
                    .sType(VK12.VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO)
                    .pNext(vulkan12Features.address())
                    .pQueueCreateInfos(queueCreateInfos)
                    .pEnabledFeatures(features)
                    .ppEnabledExtensionNames(ppExtensions);

            PointerBuffer pDevice = stack.mallocPointer(1);
            vkCheck(VK12.vkCreateDevice(physicalDevice, createInfo, null, pDevice),
                    "vkCreateDevice");
            device = new VkDevice(pDevice.get(0), physicalDevice, createInfo);

            // Retrieve queues
            PointerBuffer pQueue = stack.mallocPointer(1);
            VK12.vkGetDeviceQueue(device, graphicsQueueFamily, 0, pQueue);
            graphicsQueue = new VkQueue(pQueue.get(0), device);

            VK12.vkGetDeviceQueue(device, presentQueueFamily, 0, pQueue);
            presentQueue = new VkQueue(pQueue.get(0), device);

            LOGGER.info("Vulkan logical device created (graphics queue family: {}, present queue family: {})",
                    graphicsQueueFamily, presentQueueFamily);
        }
    }

    private String deviceTypeString(int type) {
        return switch (type) {
            case VK12.VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU -> "Discrete GPU";
            case VK12.VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU -> "Integrated GPU";
            case VK12.VK_PHYSICAL_DEVICE_TYPE_VIRTUAL_GPU -> "Virtual GPU";
            case VK12.VK_PHYSICAL_DEVICE_TYPE_CPU -> "CPU";
            default -> "Unknown";
        };
    }

    public void destroy() {
        if (device != null) {
            VK12.vkDestroyDevice(device, null);
            device = null;
        }
        if (deviceProperties != null) {
            deviceProperties.free();
            deviceProperties = null;
        }
        if (memoryProperties != null) {
            memoryProperties.free();
            memoryProperties = null;
        }
    }

    public VkPhysicalDevice getPhysicalDevice() { return physicalDevice; }
    public VkDevice getDevice() { return device; }
    public VkPhysicalDeviceProperties getDeviceProperties() { return deviceProperties; }
    public VkPhysicalDeviceMemoryProperties getMemoryProperties() { return memoryProperties; }
    public int getGraphicsQueueFamily() { return graphicsQueueFamily; }
    public int getPresentQueueFamily() { return presentQueueFamily; }
    public VkQueue getGraphicsQueue() { return graphicsQueue; }
    public VkQueue getPresentQueue() { return presentQueue; }
}
