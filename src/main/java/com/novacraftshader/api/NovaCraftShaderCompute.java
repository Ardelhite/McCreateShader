package com.novacraftshader.api;

import com.novacraftshader.capability.FeatureState;
import com.novacraftshader.core.LogicalDevice;
import com.novacraftshader.core.PhysicalDeviceInfo;
import com.novacraftshader.core.VulkanContext;

/**
 * The entry point other mods use.
 *
 * <p>Two steps, always in this order. Ask whether compute is available, and if
 * it is, open a session:
 *
 * <pre>
 * ComputeSupport support = NovaCraftShaderCompute.support();
 * if (!support.isUsable()) {
 *     LOGGER.info("Compute unavailable: {}", support.detail());
 *     return;   // carry on without it
 * }
 * try (ComputeSession session = NovaCraftShaderCompute.open("mymod")) {
 *     ...
 * }
 * </pre>
 *
 * <p>Vulkan being absent is a normal outcome, not an error, so it is reported
 * as a value rather than thrown. A mod that treats compute as optional -- which
 * every mod should, because plenty of machines cannot provide it -- never has
 * to write a catch block for the common case.
 *
 * <p>Everything here is safe to call before NovaCraftShader has finished
 * starting up; the answer will simply be that compute is not ready yet.
 */
public final class NovaCraftShaderCompute {

    private static volatile VulkanContext context;

    private NovaCraftShaderCompute() {}

    /**
     * Publish the Vulkan context. Called by NovaCraftShader during client
     * setup; not part of the API for consumers.
     */
    public static void install(VulkanContext installed) {
        context = installed;
    }

    /** Withdraw the context on shutdown. Not part of the API for consumers. */
    public static void uninstall() {
        context = null;
    }

    /**
     * Whether compute can run here, and on what.
     *
     * <p>Cheap to call and safe at any time. Worth calling rather than caching:
     * before client setup has run the answer is "not yet".
     */
    public static ComputeSupport support() {
        VulkanContext current = context;
        if (current == null) {
            return ComputeSupport.unavailable(
                    "NovaCraftShader has not finished starting up, or Vulkan was disabled.");
        }
        if (!current.state().isUsable()) {
            return ComputeSupport.unavailable(current.detail());
        }

        PhysicalDeviceInfo device = current.selectedDevice();
        if (device == null) {
            return ComputeSupport.unavailable(current.detail());
        }

        // Creating the logical device is where a portability implementation is
        // most likely to refuse, so the answer is not "usable" until it exists.
        LogicalDevice logical = current.computeDevice();
        if (logical != null && logical.isLost()) {
            return new ComputeSupport(FeatureState.FAILED,
                    "The GPU was lost: " + logical.lostReason() + ". Compute stays "
                            + "unavailable until the game is restarted.",
                    device.name(), device.type(), device.apiVersion().toString(), 0, 0);
        }
        if (logical == null || !logical.isUsable()) {
            return new ComputeSupport(FeatureState.FAILED,
                    logical == null ? "No compute device was created." : logical.detail(),
                    device.name(), device.type(), device.apiVersion().toString(), 0, 0);
        }

        return new ComputeSupport(
                FeatureState.ENABLED,
                "Compute is ready on " + device.name() + ".",
                device.name(),
                device.type(),
                device.apiVersion().toString(),
                device.limits().getOrDefault("maxComputeWorkGroupInvocations", 0L),
                device.limits().getOrDefault("maxStorageBufferRange", 0L));
    }

    /**
     * Open a session.
     *
     * @param owner who is opening it, such as a mod id. Appears in logs and
     *              leak reports, so make it recognizable.
     * @throws ComputeException if compute is unavailable. Call
     *         {@link #support()} first to avoid this.
     */
    public static ComputeSession open(String owner) {
        if (owner == null || owner.isBlank()) {
            throw new ComputeException("A session needs an owner name.");
        }

        VulkanContext current = context;
        ComputeSupport support = support();
        if (current == null || !support.isUsable()) {
            throw new ComputeException("Compute is unavailable: " + support.detail()
                    + " Check NovaCraftShaderCompute.support() before opening a session.");
        }

        return new ComputeSession(owner, current, current.computeDevice());
    }
}
