package com.novacraftshader.platform;

import org.lwjgl.vulkan.KHRPortabilityEnumeration;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Vulkan on macOS through MoltenVK, which translates to Metal.
 *
 * <p>macOS ships no Vulkan loader. LWJGL's {@code lwjgl-vulkan} natives
 * artifacts carry {@code libMoltenVK.dylib} itself and {@code VK.create()}
 * loads it as a bundled library, so this works on a machine that has never seen
 * the LunarG SDK. If someone has installed the SDK, LWJGL falls through to
 * {@code libvulkan.1.dylib} and the real loader is used instead.
 *
 * <p>That distinction matters and is why nothing here branches on the answer:
 *
 * <ul>
 *   <li>Bundled MoltenVK is an ICD with no loader in front of it. Layers are a
 *       loader feature, so Validation Layers are unavailable in this
 *       configuration -- the enumeration simply reports no layers.</li>
 *   <li>Through the LunarG loader, layers and portability enumeration behave as
 *       they do on any other platform.</li>
 * </ul>
 *
 * <p>Both cases fall out of what the enumeration reports, so the capability
 * report says which one is in effect rather than the code assuming.
 */
final class MoltenVkPlatform extends AbstractVulkanPlatform {

    static final String PORTABILITY_ENUMERATION =
            KHRPortabilityEnumeration.VK_KHR_PORTABILITY_ENUMERATION_EXTENSION_NAME;

    /**
     * Portability enumeration is defined against this extension. It was
     * promoted into Vulkan 1.1, but an implementation reporting only 1.0 still
     * needs it named explicitly.
     */
    static final String PHYSICAL_DEVICE_PROPERTIES_2 =
            "VK_KHR_get_physical_device_properties2";

    @Override
    public String name() {
        return "moltenvk";
    }

    @Override
    public String validationLayerHint() {
        return "Layers are hosted by the Vulkan loader, and macOS has none by default: "
                + "MoltenVK is loaded directly as an ICD, so no layer can be inserted. "
                + "Install the LunarG Vulkan SDK for macOS to get a loader and the layer. "
                + "Alternatively run the headless distribution on a machine that has both.";
    }

    @Override
    protected String libraryDescription() {
        return "MoltenVK bundled with LWJGL, or a LunarG Vulkan loader if one is installed";
    }

    @Override
    protected boolean bundledWithMod() {
        return true;
    }

    @Override
    protected List<String> fallbackLibraries() {
        // LWJGL tries bundled MoltenVK and then libvulkan.1.dylib on its own.
        // These cover a Homebrew or hand-installed MoltenVK that is on the
        // library path but not where LWJGL looks.
        return List.of("libMoltenVK.dylib", "MoltenVK", "vulkan");
    }

    @Override
    protected List<String> surfaceExtensionCandidates() {
        return List.of("VK_EXT_metal_surface", "VK_MVK_macos_surface");
    }

    @Override
    protected Set<String> platformOptionalExtensions(Set<String> available) {
        Set<String> wanted = new LinkedHashSet<>();
        wanted.add(PORTABILITY_ENUMERATION);
        wanted.add(PHYSICAL_DEVICE_PROPERTIES_2);
        wanted.retainAll(available);

        // Portability enumeration is meaningless without the extension it is
        // defined against, so do not request one alone.
        if (!wanted.contains(PHYSICAL_DEVICE_PROPERTIES_2)) {
            wanted.remove(PORTABILITY_ENUMERATION);
        }
        return wanted;
    }

    @Override
    protected int platformInstanceCreateFlags(Set<String> available) {
        // Only set the bit when the extension backing it was actually found.
        // Setting it otherwise makes vkCreateInstance reject the call.
        return platformOptionalExtensions(available).contains(PORTABILITY_ENUMERATION)
                ? KHRPortabilityEnumeration.VK_INSTANCE_CREATE_ENUMERATE_PORTABILITY_BIT_KHR
                : 0;
    }
}
