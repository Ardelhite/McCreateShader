package com.novacraftshader.platform;

import com.novacraftshader.DevMode;
import com.novacraftshader.capability.FeatureState;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.EXTDebugUtils;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkExtensionProperties;
import org.lwjgl.vulkan.VkLayerProperties;

import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Shared loading and instance-level enumeration for every platform.
 *
 * <p>Subclasses contribute only what genuinely differs: which native libraries
 * to look for, which surface extensions exist on that windowing system, and
 * whether portability applies.
 */
abstract class AbstractVulkanPlatform implements VulkanPlatform {

    private PlatformCapabilities capabilities;

    // ---- subclass contract ----

    /** Library names to try if LWJGL's default search order finds nothing. */
    protected abstract List<String> fallbackLibraries();

    /** One line describing what this platform relies on, for the report. */
    protected abstract String libraryDescription();

    /** Whether the mod ships the Vulkan implementation rather than the system. */
    protected abstract boolean bundledWithMod();

    /**
     * Surface extensions this windowing system might offer, in preference
     * order. Only the ones actually enumerated get enabled, so a Wayland-only
     * machine never has an X11 extension requested of it.
     */
    protected abstract List<String> surfaceExtensionCandidates();

    /** Extensions this platform wants beyond the common set, if present. */
    protected Set<String> platformOptionalExtensions(Set<String> available) {
        return Set.of();
    }

    /** Platform bits for {@code VkInstanceCreateInfo.flags}. */
    protected int platformInstanceCreateFlags(Set<String> available) {
        return 0;
    }

    // ---- VulkanPlatform ----

    @Override
    public boolean isAvailable() {
        return detectCapabilities().isUsable();
    }

    @Override
    public Set<String> requiredInstanceExtensions() {
        // Compute needs no surface and no swapchain. Nothing is required at
        // instance level, so a device that can only compute still starts.
        return Set.of();
    }

    @Override
    public Set<String> optionalInstanceExtensions() {
        PlatformCapabilities caps = detectCapabilities();
        if (!caps.isUsable()) {
            return Set.of();
        }

        Set<String> available = caps.extensions();
        Set<String> wanted = new LinkedHashSet<>(platformOptionalExtensions(available));

        // Debug utils only when validation was asked for AND the extension is
        // really there. Requesting it blindly is what turns a missing layer
        // into a failed vkCreateInstance.
        if (DevMode.isValidationRequested()) {
            wanted.add(EXTDebugUtils.VK_EXT_DEBUG_UTILS_EXTENSION_NAME);
        }

        // Surface support is forward-looking for the graphics phase. Enabling
        // it costs nothing and it never gates startup.
        wanted.add("VK_KHR_surface");
        wanted.addAll(surfaceExtensionCandidates());

        wanted.retainAll(available);
        return Set.copyOf(wanted);
    }

    @Override
    public int instanceCreateFlags() {
        PlatformCapabilities caps = detectCapabilities();
        return caps.isUsable() ? platformInstanceCreateFlags(caps.extensions()) : 0;
    }

    @Override
    public NativeLibraryPlan nativeLibraries() {
        return detectCapabilities().libraries();
    }

    @Override
    public synchronized PlatformCapabilities detectCapabilities() {
        if (capabilities == null) {
            capabilities = probe();
        }
        return capabilities;
    }

    // ---- probing ----

    private PlatformCapabilities probe() {
        if (DevMode.isVulkanForcedUnavailable()) {
            return PlatformCapabilities.unavailable(
                    "Vulkan was forced unavailable by novacraftshader.forceUnavailable. "
                            + "This exercises the path a machine with no Vulkan takes.",
                    new NativeLibraryPlan(libraryDescription(), List.of(), bundledWithMod(),
                            null, List.of()));
        }

        VulkanLoader.Result load = VulkanLoader.load(fallbackLibraries());

        List<String> candidates = new ArrayList<>();
        candidates.add("<lwjgl default search order>");
        candidates.addAll(fallbackLibraries());

        NativeLibraryPlan plan = new NativeLibraryPlan(
                libraryDescription(),
                candidates,
                bundledWithMod(),
                load.resolvedLibrary(),
                load.attempts());

        if (!load.loaded()) {
            return PlatformCapabilities.unavailable(
                    "No Vulkan implementation could be loaded. " + lastFailure(load), plan);
        }

        try {
            Set<String> layers = enumerateLayers();
            Set<String> extensions = enumerateExtensions(layers);
            // ENABLED, not AVAILABLE: the implementation is loaded and
            // answering queries right now. Whether any feature built on top of
            // it gets turned on is a separate decision with its own state.
            return new PlatformCapabilities(
                    FeatureState.ENABLED,
                    "Loaded via " + load.resolvedLibrary(),
                    load.apiVersion(),
                    extensions,
                    layers,
                    plan);
        } catch (Throwable t) {
            // The library loaded but will not answer questions about itself.
            // Treat that as broken rather than assuming defaults.
            return new PlatformCapabilities(
                    FeatureState.FAILED,
                    "Vulkan loaded but instance enumeration failed: " + t,
                    load.apiVersion(),
                    Set.of(),
                    Set.of(),
                    plan);
        }
    }

    private static String lastFailure(VulkanLoader.Result load) {
        List<NativeLibraryPlan.LoadAttempt> attempts = load.attempts();
        if (attempts.isEmpty()) {
            return "No load was attempted.";
        }
        NativeLibraryPlan.LoadAttempt last = attempts.get(attempts.size() - 1);
        return "Last attempt (" + last.library() + "): " + last.detail();
    }

    private static Set<String> enumerateLayers() {
        Set<String> layers = new TreeSet<>();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer count = stack.mallocInt(1);
            if (VK10.vkEnumerateInstanceLayerProperties(count, null) != VK10.VK_SUCCESS
                    || count.get(0) == 0) {
                return layers;
            }

            VkLayerProperties.Buffer properties = VkLayerProperties.malloc(count.get(0), stack);
            if (VK10.vkEnumerateInstanceLayerProperties(count, properties) != VK10.VK_SUCCESS) {
                return layers;
            }
            for (int i = 0; i < count.get(0); i++) {
                layers.add(properties.get(i).layerNameString());
            }
        }
        return layers;
    }

    /**
     * Enumerate instance extensions from the implementation and from every
     * available layer.
     *
     * <p>Layers contribute extensions of their own -- most importantly the
     * validation layer provides {@code VK_EXT_debug_utils}. Querying only the
     * implementation would miss it and report debug messaging as unavailable on
     * machines where it works.
     */
    private static Set<String> enumerateExtensions(Set<String> layers) {
        Set<String> extensions = new TreeSet<>(extensionsOf(null));
        for (String layer : layers) {
            extensions.addAll(extensionsOf(layer));
        }
        return extensions;
    }

    private static Set<String> extensionsOf(String layer) {
        Set<String> extensions = new TreeSet<>();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer count = stack.mallocInt(1);
            if (VK10.vkEnumerateInstanceExtensionProperties(layer, count, null) != VK10.VK_SUCCESS
                    || count.get(0) == 0) {
                return extensions;
            }

            VkExtensionProperties.Buffer properties =
                    VkExtensionProperties.malloc(count.get(0), stack);
            if (VK10.vkEnumerateInstanceExtensionProperties(layer, count, properties)
                    != VK10.VK_SUCCESS) {
                return extensions;
            }
            for (int i = 0; i < count.get(0); i++) {
                extensions.add(properties.get(i).extensionNameString());
            }
        }
        return extensions;
    }
}
