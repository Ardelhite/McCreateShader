package com.novacraftshader.core;

import com.novacraftshader.capability.ApiVersion;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRPortabilitySubset;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkExtensionProperties;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceFeatures;
import org.lwjgl.vulkan.VkPhysicalDeviceFeatures2;
import org.lwjgl.vulkan.VkPhysicalDeviceLimits;
import org.lwjgl.vulkan.VkPhysicalDeviceMemoryProperties;
import org.lwjgl.vulkan.VkPhysicalDevicePortabilitySubsetFeaturesKHR;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;
import org.lwjgl.vulkan.VkQueueFamilyProperties;

import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;
import java.util.TreeSet;

/**
 * Everything worth knowing about one physical device, captured in a form that
 * serializes straight into {@code capabilities.json}.
 *
 * <p>This is what makes a failure on someone else's machine reproducible: the
 * GPU, the driver, and the exact set of extensions, features and limits that
 * were in play.
 */
public record PhysicalDeviceInfo(
        int index,
        String name,
        String type,
        String vendorId,
        String deviceId,
        String driverVersion,
        ApiVersion apiVersion,
        List<QueueFamily> queueFamilies,
        List<String> extensions,
        Map<String, Boolean> features,
        Map<String, Long> limits,
        List<MemoryHeap> memoryHeaps,
        Map<String, Boolean> portabilitySubset,
        String portabilityNote
) {

    /**
     * A queue family, with its flags spelled out.
     *
     * @param index      family index passed to device creation
     * @param queueCount how many queues the family has
     * @param flags      GRAPHICS, COMPUTE, TRANSFER and friends
     */
    public record QueueFamily(int index, int queueCount, String flags) {

        public boolean supportsCompute() {
            return flags.contains("COMPUTE");
        }

        public boolean supportsGraphics() {
            return flags.contains("GRAPHICS");
        }
    }

    /**
     * A memory heap.
     *
     * @param index      heap index
     * @param sizeBytes  heap size
     * @param deviceLocal whether the heap lives on the GPU
     */
    public record MemoryHeap(int index, long sizeBytes, boolean deviceLocal) {
    }

    /** Whether any queue family can run compute work. */
    public boolean hasComputeQueue() {
        return queueFamilies.stream().anyMatch(QueueFamily::supportsCompute);
    }

    /** Whether any queue family can run graphics work. */
    public boolean hasGraphicsQueue() {
        return queueFamilies.stream().anyMatch(QueueFamily::supportsGraphics);
    }

    public boolean hasExtension(String extension) {
        return extensions.contains(extension);
    }

    /** Total size of all device-local heaps, used as a rough capacity signal. */
    public long deviceLocalMemoryBytes() {
        return memoryHeaps.stream().filter(MemoryHeap::deviceLocal).mapToLong(MemoryHeap::sizeBytes).sum();
    }

    /**
     * Query everything about a device.
     *
     * @param device            the device to inspect
     * @param index             its position in the enumeration
     * @param instanceApiVersion the instance API version, which decides whether
     *                          the {@code features2} query is available
     */
    public static PhysicalDeviceInfo query(VkPhysicalDevice device,
                                           int index,
                                           ApiVersion instanceApiVersion) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDeviceProperties properties = VkPhysicalDeviceProperties.malloc(stack);
            VK10.vkGetPhysicalDeviceProperties(device, properties);

            List<String> extensions = queryExtensions(device, stack);
            String portabilityNote;
            Map<String, Boolean> portability = Map.of();

            if (!extensions.contains(KHRPortabilitySubset.VK_KHR_PORTABILITY_SUBSET_EXTENSION_NAME)) {
                portabilityNote = "Device is not a portability implementation; no subset limits apply.";
            } else if (!instanceApiVersion.isAtLeast(1, 1)) {
                // vkGetPhysicalDeviceFeatures2 arrived in 1.1. Without it the
                // subset features cannot be read, and guessing them would be
                // worse than saying so.
                portabilityNote = "Portability subset present but instance API is "
                        + instanceApiVersion + "; features2 query needs 1.1 or later.";
            } else {
                portability = queryPortabilitySubset(device, stack);
                portabilityNote = "Portability subset reported; unsupported entries below are "
                        + "capability gaps that must be degraded around.";
            }

            return new PhysicalDeviceInfo(
                    index,
                    properties.deviceNameString(),
                    deviceTypeName(properties.deviceType()),
                    String.format("0x%04X", properties.vendorID()),
                    String.format("0x%04X", properties.deviceID()),
                    formatDriverVersion(properties.vendorID(), properties.driverVersion()),
                    ApiVersion.decode(properties.apiVersion()),
                    queryQueueFamilies(device, stack),
                    extensions,
                    queryFeatures(device, stack),
                    queryLimits(properties.limits()),
                    queryMemoryHeaps(device, stack),
                    portability,
                    portabilityNote);
        }
    }

    // ---- queries ----

    private static List<QueueFamily> queryQueueFamilies(VkPhysicalDevice device, MemoryStack stack) {
        IntBuffer count = stack.mallocInt(1);
        VK10.vkGetPhysicalDeviceQueueFamilyProperties(device, count, null);

        List<QueueFamily> families = new ArrayList<>(count.get(0));
        if (count.get(0) == 0) {
            return families;
        }

        VkQueueFamilyProperties.Buffer properties =
                VkQueueFamilyProperties.malloc(count.get(0), stack);
        VK10.vkGetPhysicalDeviceQueueFamilyProperties(device, count, properties);

        for (int i = 0; i < count.get(0); i++) {
            VkQueueFamilyProperties family = properties.get(i);
            families.add(new QueueFamily(i, family.queueCount(), queueFlagNames(family.queueFlags())));
        }
        return families;
    }

    private static List<String> queryExtensions(VkPhysicalDevice device, MemoryStack stack) {
        IntBuffer count = stack.mallocInt(1);
        if (VK10.vkEnumerateDeviceExtensionProperties(device, (String) null, count, null)
                != VK10.VK_SUCCESS || count.get(0) == 0) {
            return List.of();
        }

        VkExtensionProperties.Buffer properties = VkExtensionProperties.malloc(count.get(0), stack);
        if (VK10.vkEnumerateDeviceExtensionProperties(device, (String) null, count, properties)
                != VK10.VK_SUCCESS) {
            return List.of();
        }

        TreeSet<String> extensions = new TreeSet<>();
        for (int i = 0; i < count.get(0); i++) {
            extensions.add(properties.get(i).extensionNameString());
        }
        return List.copyOf(extensions);
    }

    /**
     * A curated set of device features.
     *
     * <p>Not all 55: these are the ones that decide whether compute works, plus
     * the ones MoltenVK is known to withhold. The existing Forge implementation
     * enabled multiDrawIndirect unconditionally, which is exactly the kind of
     * assumption this record exists to replace.
     */
    private static Map<String, Boolean> queryFeatures(VkPhysicalDevice device, MemoryStack stack) {
        VkPhysicalDeviceFeatures features = VkPhysicalDeviceFeatures.malloc(stack);
        VK10.vkGetPhysicalDeviceFeatures(device, features);

        Map<String, Boolean> map = new LinkedHashMap<>();
        map.put("multiDrawIndirect", features.multiDrawIndirect());
        map.put("drawIndirectFirstInstance", features.drawIndirectFirstInstance());
        map.put("samplerAnisotropy", features.samplerAnisotropy());
        map.put("shaderInt64", features.shaderInt64());
        map.put("shaderInt16", features.shaderInt16());
        map.put("shaderFloat64", features.shaderFloat64());
        map.put("shaderStorageImageExtendedFormats", features.shaderStorageImageExtendedFormats());
        map.put("shaderStorageBufferArrayDynamicIndexing",
                features.shaderStorageBufferArrayDynamicIndexing());
        map.put("shaderStorageImageArrayDynamicIndexing",
                features.shaderStorageImageArrayDynamicIndexing());
        map.put("fragmentStoresAndAtomics", features.fragmentStoresAndAtomics());
        map.put("vertexPipelineStoresAndAtomics", features.vertexPipelineStoresAndAtomics());
        map.put("textureCompressionBC", features.textureCompressionBC());
        map.put("textureCompressionETC2", features.textureCompressionETC2());
        map.put("textureCompressionASTC_LDR", features.textureCompressionASTC_LDR());
        map.put("independentBlend", features.independentBlend());
        map.put("geometryShader", features.geometryShader());
        map.put("tessellationShader", features.tessellationShader());
        map.put("depthClamp", features.depthClamp());
        map.put("fillModeNonSolid", features.fillModeNonSolid());
        map.put("pipelineStatisticsQuery", features.pipelineStatisticsQuery());
        return map;
    }

    private static Map<String, Long> queryLimits(VkPhysicalDeviceLimits limits) {
        Map<String, Long> map = new LinkedHashMap<>();
        map.put("maxComputeSharedMemorySize", Integer.toUnsignedLong(limits.maxComputeSharedMemorySize()));
        map.put("maxComputeWorkGroupInvocations",
                Integer.toUnsignedLong(limits.maxComputeWorkGroupInvocations()));
        map.put("maxComputeWorkGroupCountX", Integer.toUnsignedLong(limits.maxComputeWorkGroupCount(0)));
        map.put("maxComputeWorkGroupCountY", Integer.toUnsignedLong(limits.maxComputeWorkGroupCount(1)));
        map.put("maxComputeWorkGroupCountZ", Integer.toUnsignedLong(limits.maxComputeWorkGroupCount(2)));
        map.put("maxComputeWorkGroupSizeX", Integer.toUnsignedLong(limits.maxComputeWorkGroupSize(0)));
        map.put("maxComputeWorkGroupSizeY", Integer.toUnsignedLong(limits.maxComputeWorkGroupSize(1)));
        map.put("maxComputeWorkGroupSizeZ", Integer.toUnsignedLong(limits.maxComputeWorkGroupSize(2)));
        map.put("maxStorageBufferRange", Integer.toUnsignedLong(limits.maxStorageBufferRange()));
        map.put("maxUniformBufferRange", Integer.toUnsignedLong(limits.maxUniformBufferRange()));
        map.put("maxMemoryAllocationCount", Integer.toUnsignedLong(limits.maxMemoryAllocationCount()));
        map.put("maxBoundDescriptorSets", Integer.toUnsignedLong(limits.maxBoundDescriptorSets()));
        map.put("maxPushConstantsSize", Integer.toUnsignedLong(limits.maxPushConstantsSize()));
        map.put("maxImageDimension2D", Integer.toUnsignedLong(limits.maxImageDimension2D()));
        map.put("minUniformBufferOffsetAlignment", limits.minUniformBufferOffsetAlignment());
        map.put("minStorageBufferOffsetAlignment", limits.minStorageBufferOffsetAlignment());
        map.put("nonCoherentAtomSize", limits.nonCoherentAtomSize());
        return map;
    }

    private static List<MemoryHeap> queryMemoryHeaps(VkPhysicalDevice device, MemoryStack stack) {
        VkPhysicalDeviceMemoryProperties properties =
                VkPhysicalDeviceMemoryProperties.malloc(stack);
        VK10.vkGetPhysicalDeviceMemoryProperties(device, properties);

        List<MemoryHeap> heaps = new ArrayList<>(properties.memoryHeapCount());
        for (int i = 0; i < properties.memoryHeapCount(); i++) {
            boolean deviceLocal =
                    (properties.memoryHeaps(i).flags() & VK10.VK_MEMORY_HEAP_DEVICE_LOCAL_BIT) != 0;
            heaps.add(new MemoryHeap(i, properties.memoryHeaps(i).size(), deviceLocal));
        }
        return heaps;
    }

    private static Map<String, Boolean> queryPortabilitySubset(VkPhysicalDevice device,
                                                               MemoryStack stack) {
        VkPhysicalDevicePortabilitySubsetFeaturesKHR subset =
                VkPhysicalDevicePortabilitySubsetFeaturesKHR.calloc(stack)
                        .sType(KHRPortabilitySubset
                                .VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PORTABILITY_SUBSET_FEATURES_KHR);

        VkPhysicalDeviceFeatures2 features2 = VkPhysicalDeviceFeatures2.calloc(stack)
                .sType(VK11.VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2)
                .pNext(subset.address());

        VK11.vkGetPhysicalDeviceFeatures2(device, features2);

        Map<String, Boolean> map = new LinkedHashMap<>();
        map.put("imageViewFormatSwizzle", subset.imageViewFormatSwizzle());
        map.put("imageViewFormatReinterpretation", subset.imageViewFormatReinterpretation());
        map.put("constantAlphaColorBlendFactors", subset.constantAlphaColorBlendFactors());
        map.put("events", subset.events());
        map.put("multisampleArrayImage", subset.multisampleArrayImage());
        map.put("mutableComparisonSamplers", subset.mutableComparisonSamplers());
        map.put("pointPolygons", subset.pointPolygons());
        map.put("samplerMipLodBias", subset.samplerMipLodBias());
        map.put("separateStencilMaskRef", subset.separateStencilMaskRef());
        map.put("shaderSampleRateInterpolationFunctions",
                subset.shaderSampleRateInterpolationFunctions());
        map.put("tessellationIsolines", subset.tessellationIsolines());
        map.put("tessellationPointMode", subset.tessellationPointMode());
        map.put("triangleFans", subset.triangleFans());
        map.put("vertexAttributeAccessBeyondStride", subset.vertexAttributeAccessBeyondStride());
        return map;
    }

    // ---- formatting ----

    private static String deviceTypeName(int type) {
        return switch (type) {
            case VK10.VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU -> "INTEGRATED_GPU";
            case VK10.VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU -> "DISCRETE_GPU";
            case VK10.VK_PHYSICAL_DEVICE_TYPE_VIRTUAL_GPU -> "VIRTUAL_GPU";
            case VK10.VK_PHYSICAL_DEVICE_TYPE_CPU -> "CPU";
            default -> "OTHER";
        };
    }

    private static String queueFlagNames(int flags) {
        StringJoiner joiner = new StringJoiner("|");
        if ((flags & VK10.VK_QUEUE_GRAPHICS_BIT) != 0) {
            joiner.add("GRAPHICS");
        }
        if ((flags & VK10.VK_QUEUE_COMPUTE_BIT) != 0) {
            joiner.add("COMPUTE");
        }
        if ((flags & VK10.VK_QUEUE_TRANSFER_BIT) != 0) {
            joiner.add("TRANSFER");
        }
        if ((flags & VK10.VK_QUEUE_SPARSE_BINDING_BIT) != 0) {
            joiner.add("SPARSE_BINDING");
        }
        if ((flags & VK11.VK_QUEUE_PROTECTED_BIT) != 0) {
            joiner.add("PROTECTED");
        }
        return joiner.length() == 0 ? "NONE" : joiner.toString();
    }

    /**
     * Driver versions are vendor-encoded. NVIDIA and Intel-on-Windows pack them
     * differently from the Vulkan default, so the raw value is kept alongside
     * the decoded one rather than silently mis-decoded.
     */
    private static String formatDriverVersion(int vendorId, int version) {
        String decoded = switch (vendorId) {
            case 0x10DE -> ((version >>> 22) & 0x3FF) + "." + ((version >>> 14) & 0xFF)
                    + "." + ((version >>> 6) & 0xFF) + "." + (version & 0x3F);
            case 0x8086 -> (version >>> 14) + "." + (version & 0x3FFF);
            default -> ApiVersion.decode(version).toString();
        };
        return decoded + " (raw " + Integer.toUnsignedString(version) + ")";
    }
}
