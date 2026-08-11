package com.novacraftshader.core;

import com.novacraftshader.capability.ApiVersion;
import com.novacraftshader.capability.FeatureState;
import com.novacraftshader.diagnostics.ValidationMessageCollector;
import com.novacraftshader.platform.PlatformCapabilities;
import com.novacraftshader.platform.VulkanPlatform;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkInstance;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * The mod's live Vulkan state: an instance, the devices it found, and the one
 * it chose.
 *
 * <p>Phase 0 probed and tore everything down again. Compute needs the instance
 * to outlive the report, so this owns it for the length of the session and
 * hands out a logical device on demand.
 *
 * <p>Creating one never throws. A context that could not reach a device answers
 * {@link #state()} with why, and the rest of the mod stays out of the way.
 */
public final class VulkanContext implements AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(VulkanContext.class);

    private final VulkanPlatform platform;
    private final PlatformCapabilities platformCapabilities;
    private final VulkanInstanceManager instance;
    private final List<PhysicalDeviceInfo> devices;
    private final List<VkPhysicalDevice> handles;
    private final PhysicalDeviceSelector.Selection selection;

    private LogicalDevice computeDevice;
    private boolean computeAttempted;
    private ShaderCompiler shaderCompiler;
    private boolean compilerAttempted;
    private PipelineCache pipelineCache;
    private boolean cacheAttempted;
    private java.nio.file.Path pipelineCachePath;

    private VulkanContext(VulkanPlatform platform,
                          PlatformCapabilities platformCapabilities,
                          VulkanInstanceManager instance,
                          List<PhysicalDeviceInfo> devices,
                          List<VkPhysicalDevice> handles,
                          PhysicalDeviceSelector.Selection selection) {
        this.platform = platform;
        this.platformCapabilities = platformCapabilities;
        this.instance = instance;
        this.devices = List.copyOf(devices);
        this.handles = List.copyOf(handles);
        this.selection = selection;
    }

    /**
     * Bring up Vulkan as far as this machine allows.
     *
     * @param platform   the platform to use
     * @param validation collector for debug messages, or null
     */
    public static VulkanContext create(VulkanPlatform platform,
                                       ValidationMessageCollector validation) {
        PlatformCapabilities caps = platform.detectCapabilities();
        VulkanInstanceManager instance = caps.isUsable()
                ? VulkanInstanceManager.create(platform, validation)
                : VulkanInstanceManager.unavailable(caps.detail());

        List<PhysicalDeviceInfo> devices = new ArrayList<>();
        List<VkPhysicalDevice> handles = new ArrayList<>();
        if (instance.isUsable()) {
            enumerate(instance.instance(), instance.apiVersion(), devices, handles);
        }

        PhysicalDeviceSelector.Selection selection =
                new PhysicalDeviceSelector(PhysicalDeviceSelector.Requirements.compute())
                        .select(devices);

        return new VulkanContext(platform, caps, instance, devices, handles, selection);
    }

    // ---- state ----

    /** Whether an instance exists and a device was chosen. */
    public FeatureState state() {
        if (!platformCapabilities.isUsable()) {
            return FeatureState.UNAVAILABLE;
        }
        if (!instance.isUsable()) {
            return instance.state();
        }
        return selection.hasDevice() ? FeatureState.ENABLED : FeatureState.UNAVAILABLE;
    }

    /** Why the context is in its current state, in terms a user can act on. */
    public String detail() {
        if (!platformCapabilities.isUsable()) {
            return platformCapabilities.detail();
        }
        if (!instance.isUsable()) {
            return instance.detail();
        }
        return selection.reason();
    }

    public VulkanPlatform platform() {
        return platform;
    }

    public PlatformCapabilities platformCapabilities() {
        return platformCapabilities;
    }

    public VulkanInstanceManager instance() {
        return instance;
    }

    public List<PhysicalDeviceInfo> devices() {
        return devices;
    }

    public PhysicalDeviceSelector.Selection selection() {
        return selection;
    }

    public ApiVersion apiVersion() {
        return instance.apiVersion();
    }

    /** Description of the chosen device, or null if none qualified. */
    public PhysicalDeviceInfo selectedDevice() {
        return selection.selected();
    }

    /** Handle for the chosen device, or null if none qualified. */
    public VkPhysicalDevice selectedHandle() {
        PhysicalDeviceInfo chosen = selection.selected();
        return chosen == null ? null : handles.get(chosen.index());
    }

    /**
     * The logical device for compute work, creating it on first use.
     *
     * <p>Deferred rather than created up front: a session that never asks for
     * compute should not be holding a device open, and device creation is the
     * step most likely to fail on a portability implementation.
     *
     * @return the device, or null when one could not be created
     */
    public synchronized LogicalDevice computeDevice() {
        if (!computeAttempted) {
            computeAttempted = true;
            PhysicalDeviceInfo chosen = selectedDevice();
            if (chosen != null) {
                computeDevice = LogicalDevice.create(selectedHandle(), chosen);
                if (!computeDevice.isUsable()) {
                    LOGGER.warn("Compute device unavailable: {}", computeDevice.detail());
                }
            }
        }
        return computeDevice;
    }

    /**
     * Where the pipeline cache is kept between launches.
     *
     * <p>Set before the first pipeline is built. Without it the cache lives
     * only for this session, which still helps within a launch but leaves the
     * first use of every shader paying full price.
     */
    public synchronized void setPipelineCachePath(java.nio.file.Path path) {
        this.pipelineCachePath = path;
    }

    /**
     * The pipeline cache, opened on first use.
     *
     * @return the cache handle, or VK_NULL_HANDLE when there is none
     */
    public synchronized long pipelineCacheHandle() {
        if (!cacheAttempted) {
            cacheAttempted = true;
            LogicalDevice compute = computeDevice();
            if (compute != null && compute.isUsable()) {
                pipelineCache = PipelineCache.open(compute, pipelineCachePath);
            }
        }
        return pipelineCache == null ? VK10.VK_NULL_HANDLE : pipelineCache.handle();
    }

    /** The pipeline cache itself, or null when there is none. */
    public synchronized PipelineCache pipelineCache() {
        pipelineCacheHandle();
        return pipelineCache;
    }

    /**
     * The session's shader compiler, created on first use.
     *
     * <p>Shared rather than per-caller so its cache spans the session. A
     * compiler created and thrown away per compilation has a cache that can
     * never hit, which is what the previous implementation did.
     *
     * @return the compiler, or null if shaderc could not start
     */
    public synchronized ShaderCompiler shaderCompiler() {
        if (!compilerAttempted) {
            compilerAttempted = true;
            shaderCompiler = ShaderCompiler.create();
        }
        return shaderCompiler;
    }

    @Override
    public void close() {
        if (pipelineCache != null) {
            // Saves on the way out, so the next launch starts warm.
            pipelineCache.close();
            pipelineCache = null;
        }
        if (shaderCompiler != null) {
            shaderCompiler.close();
            shaderCompiler = null;
        }
        if (computeDevice != null) {
            computeDevice.close();
            computeDevice = null;
        }
        instance.close();
    }

    // ---- enumeration ----

    private static void enumerate(VkInstance instance,
                                  ApiVersion apiVersion,
                                  List<PhysicalDeviceInfo> devices,
                                  List<VkPhysicalDevice> handles) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer count = stack.mallocInt(1);
            int result = VK10.vkEnumeratePhysicalDevices(instance, count, null);
            if (result != VK10.VK_SUCCESS || count.get(0) == 0) {
                LOGGER.info("No physical devices: {}", VulkanResult.describe(result));
                return;
            }

            PointerBuffer pointers = stack.mallocPointer(count.get(0));
            result = VK10.vkEnumeratePhysicalDevices(instance, count, pointers);
            if (result != VK10.VK_SUCCESS) {
                LOGGER.warn("vkEnumeratePhysicalDevices failed: {}",
                        VulkanResult.describe(result));
                return;
            }

            for (int i = 0; i < count.get(0); i++) {
                VkPhysicalDevice device = new VkPhysicalDevice(pointers.get(i), instance);
                handles.add(device);
                devices.add(PhysicalDeviceInfo.query(device, i, apiVersion));
            }
        }
    }
}
