package com.novacraftshader.core;

import com.novacraftshader.DevMode;
import com.novacraftshader.capability.ApiVersion;
import com.novacraftshader.capability.FeatureState;
import com.novacraftshader.diagnostics.ValidationMessageCollector;
import com.novacraftshader.platform.PlatformCapabilities;
import com.novacraftshader.platform.VulkanPlatform;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.EXTDebugUtils;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkApplicationInfo;
import org.lwjgl.vulkan.VkInstance;
import org.lwjgl.vulkan.VkInstanceCreateInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;

/**
 * Owns the {@code VkInstance}.
 *
 * <p>Everything enabled here was first confirmed present by the platform layer,
 * so {@code vkCreateInstance} is never asked for an extension or layer the
 * implementation did not report. Failure is a state on this object, not an
 * exception: the game has to keep running on OpenGL either way.
 */
public final class VulkanInstanceManager implements AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(VulkanInstanceManager.class);

    private final FeatureState state;
    private final String detail;
    private final VkInstance instance;
    private final ApiVersion apiVersion;
    private final List<String> enabledExtensions;
    private final List<String> enabledLayers;
    private final ValidationMessageCollector validation;

    private VulkanInstanceManager(FeatureState state,
                                  String detail,
                                  VkInstance instance,
                                  ApiVersion apiVersion,
                                  List<String> enabledExtensions,
                                  List<String> enabledLayers,
                                  ValidationMessageCollector validation) {
        this.state = state;
        this.detail = detail;
        this.instance = instance;
        this.apiVersion = apiVersion;
        this.enabledExtensions = List.copyOf(enabledExtensions);
        this.enabledLayers = List.copyOf(enabledLayers);
        this.validation = validation;
    }

    /**
     * Create the instance for the given platform.
     *
     * @param platform   the platform whose capabilities decide what is enabled
     * @param validation collector for debug messages, or null to skip debug
     *                   messaging entirely
     * @return a manager that is either usable or carries the reason it is not
     */
    public static VulkanInstanceManager create(VulkanPlatform platform,
                                               ValidationMessageCollector validation) {
        PlatformCapabilities caps = platform.detectCapabilities();
        if (!caps.isUsable()) {
            return failed(FeatureState.UNAVAILABLE, caps.detail());
        }

        List<String> extensions = new ArrayList<>(platform.requiredInstanceExtensions());
        for (String extension : platform.optionalInstanceExtensions()) {
            if (!extensions.contains(extension)) {
                extensions.add(extension);
            }
        }

        List<String> layers = new ArrayList<>();
        if (DevMode.isValidationRequested()) {
            if (caps.hasLayer(VulkanPlatform.VALIDATION_LAYER)) {
                layers.add(VulkanPlatform.VALIDATION_LAYER);
            } else {
                // Expected on macOS: MoltenVK is loaded as an ICD with no
                // loader in front of it, and layers are a loader feature.
                LOGGER.info("Validation requested but {} is not present; continuing without it",
                        VulkanPlatform.VALIDATION_LAYER);
            }
        }

        boolean debugMessaging = validation != null
                && extensions.contains(EXTDebugUtils.VK_EXT_DEBUG_UTILS_EXTENSION_NAME);

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkApplicationInfo appInfo = VkApplicationInfo.calloc(stack)
                    .sType(VK10.VK_STRUCTURE_TYPE_APPLICATION_INFO)
                    .pApplicationName(stack.UTF8("NovaCraftShader"))
                    .applicationVersion(VK10.VK_MAKE_VERSION(0, 1, 0))
                    .pEngineName(stack.UTF8("NovaCraftShader"))
                    .engineVersion(VK10.VK_MAKE_VERSION(0, 1, 0))
                    // Ask for exactly what the implementation said it supports.
                    // Asking higher is what produces VK_ERROR_INCOMPATIBLE_DRIVER.
                    .apiVersion(packed(caps.apiVersion()));

            VkInstanceCreateInfo createInfo = VkInstanceCreateInfo.calloc(stack)
                    .sType(VK10.VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO)
                    .flags(platform.instanceCreateFlags())
                    .pApplicationInfo(appInfo)
                    .ppEnabledExtensionNames(utf8List(stack, extensions))
                    .ppEnabledLayerNames(utf8List(stack, layers));

            if (debugMessaging) {
                // Chaining the messenger here is the only way to see messages
                // emitted by vkCreateInstance itself.
                createInfo.pNext(validation.createInfo(stack).address());
            }

            PointerBuffer pInstance = stack.mallocPointer(1);
            int result = VK10.vkCreateInstance(createInfo, null, pInstance);
            if (result != VK10.VK_SUCCESS) {
                return failed(FeatureState.FAILED, describeCreateFailure(result, extensions, layers));
            }

            VkInstance instance = new VkInstance(pInstance.get(0), createInfo);

            if (debugMessaging && !validation.attach(instance)) {
                LOGGER.warn("Debug messenger could not be attached; "
                        + "validation messages will only cover instance creation");
            }

            LOGGER.info("Vulkan instance created (API {}, {} extensions, {} layers)",
                    caps.apiVersion(), extensions.size(), layers.size());

            return new VulkanInstanceManager(
                    FeatureState.ENABLED,
                    "Instance created via " + platform.name(),
                    instance,
                    caps.apiVersion(),
                    extensions,
                    layers,
                    debugMessaging ? validation : null);
        }
    }

    public FeatureState state() {
        return state;
    }

    public String detail() {
        return detail;
    }

    /** The instance, or null when {@link #state()} is not usable. */
    public VkInstance instance() {
        return instance;
    }

    public ApiVersion apiVersion() {
        return apiVersion;
    }

    public List<String> enabledExtensions() {
        return enabledExtensions;
    }

    public List<String> enabledLayers() {
        return enabledLayers;
    }

    public boolean isUsable() {
        return instance != null && state.isUsable();
    }

    @Override
    public void close() {
        if (instance == null) {
            return;
        }
        if (validation != null) {
            validation.detach(instance);
        }
        VK10.vkDestroyInstance(instance, null);
    }

    // ---- helpers ----

    /** A manager for a machine where no instance can exist. */
    static VulkanInstanceManager unavailable(String detail) {
        return new VulkanInstanceManager(
                FeatureState.UNAVAILABLE, detail, null, ApiVersion.NONE,
                List.of(), List.of(), null);
    }

    private static VulkanInstanceManager failed(FeatureState state, String detail) {
        LOGGER.warn("Vulkan instance unavailable: {}", detail);
        return new VulkanInstanceManager(
                state, detail, null, ApiVersion.NONE, List.of(), List.of(), null);
    }

    private static String describeCreateFailure(int result,
                                                List<String> extensions,
                                                List<String> layers) {
        // Name what was asked for, so a user reading this can see which
        // extension or layer to install rather than just a numeric code.
        return "vkCreateInstance returned " + VulkanResult.name(result)
                + ". Requested extensions: " + (extensions.isEmpty() ? "(none)" : extensions)
                + ". Requested layers: " + (layers.isEmpty() ? "(none)" : layers) + ".";
    }

    private static int packed(ApiVersion version) {
        return (version.major() << 22) | (version.minor() << 12) | version.patch();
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
