package com.novacraftshader.diagnostics;

import com.novacraftshader.capability.ApiVersion;
import com.novacraftshader.capability.FeatureState;
import com.novacraftshader.core.PhysicalDeviceInfo;
import com.novacraftshader.core.PhysicalDeviceSelector;
import com.novacraftshader.platform.NativeLibraryPlan;

import java.util.List;
import java.util.Set;

/**
 * The contents of {@code capabilities.json}.
 *
 * <p>Per the project plan section 13, a report has to carry enough for the same
 * failure to be reproduced elsewhere: the environment, which Vulkan
 * implementation loaded and how, what every GPU offered, and which one was
 * chosen and why.
 *
 * @param schemaVersion  bumped when the shape changes, so readers can adapt
 * @param generatedAt    ISO-8601 timestamp
 * @param environment    OS, Java and mod versions
 * @param platform       what the platform layer found before any instance existed
 * @param instance       what was actually enabled on the instance
 * @param devices        every physical device enumerated
 * @param selection      which device won, and why each candidate did or did not
 * @param validation     the state of validation messaging
 */
public record CapabilityReport(
        int schemaVersion,
        String generatedAt,
        Environment environment,
        PlatformSection platform,
        InstanceSection instance,
        List<PhysicalDeviceInfo> devices,
        PhysicalDeviceSelector.Selection selection,
        ValidationSection validation
) {

    /** Current schema version. Bump on any field change. */
    public static final int SCHEMA_VERSION = 1;

    /**
     * @param osName        operating system name
     * @param osVersion     operating system version
     * @param osArch        CPU architecture
     * @param javaVersion   JVM version
     * @param lwjglVersion  LWJGL version, which pins the Vulkan bindings
     * @param modVersion    NovaCraftShader version
     * @param minecraftVersion Minecraft version
     * @param neoForgeVersion  NeoForge version
     */
    public record Environment(
            String osName,
            String osVersion,
            String osArch,
            String javaVersion,
            String lwjglVersion,
            String modVersion,
            String minecraftVersion,
            String neoForgeVersion
    ) {
    }

    /**
     * @param name        platform identifier
     * @param state       whether Vulkan loaded, and how well
     * @param detail      why it is in that state
     * @param apiVersion  highest instance API version supported
     * @param extensions  instance extensions the implementation reports
     * @param layers      instance layers the implementation reports
     * @param libraries   which library loaded, and everything that was tried
     */
    public record PlatformSection(
            String name,
            FeatureState state,
            String detail,
            ApiVersion apiVersion,
            Set<String> extensions,
            Set<String> layers,
            NativeLibraryPlan libraries
    ) {
    }

    /**
     * @param state      whether the instance was created
     * @param detail     why it is in that state
     * @param apiVersion the API version requested
     * @param enabledExtensions extensions actually enabled
     * @param enabledLayers     layers actually enabled
     * @param instanceCreateFlags the flags word, for portability diagnosis
     */
    public record InstanceSection(
            FeatureState state,
            String detail,
            ApiVersion apiVersion,
            List<String> enabledExtensions,
            List<String> enabledLayers,
            String instanceCreateFlags
    ) {
    }

    /**
     * @param state        whether validation messaging is running
     * @param detail       why it is in that state
     * @param messageCount messages seen while the report was being produced
     */
    public record ValidationSection(FeatureState state, String detail, int messageCount) {
    }
}
