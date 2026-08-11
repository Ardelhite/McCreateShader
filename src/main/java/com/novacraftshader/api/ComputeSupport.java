package com.novacraftshader.api;

import com.novacraftshader.capability.FeatureState;

/**
 * Whether compute is usable here, and on what.
 *
 * <p>Asked before anything else. A mod that depends on this API has to be able
 * to find out that Vulkan is unavailable without catching an exception, because
 * on a good number of machines that is simply the answer.
 *
 * @param state       whether compute can run
 * @param detail      why it is in this state, in terms a user can act on
 * @param deviceName  the GPU, or null when there is none
 * @param deviceType  DISCRETE_GPU, INTEGRATED_GPU, CPU and so on, or null
 * @param apiVersion  the Vulkan version in use, or null
 * @param maxWorkgroupInvocations largest local size the device permits, or 0
 * @param maxStorageBufferBytes   largest storage buffer range, or 0
 */
public record ComputeSupport(
        FeatureState state,
        String detail,
        String deviceName,
        String deviceType,
        String apiVersion,
        long maxWorkgroupInvocations,
        long maxStorageBufferBytes
) {

    /** Whether {@link NovaCraftShaderCompute#open()} can be expected to succeed. */
    public boolean isUsable() {
        return state.isUsable();
    }

    static ComputeSupport unavailable(String detail) {
        return new ComputeSupport(FeatureState.UNAVAILABLE, detail, null, null, null, 0, 0);
    }

    @Override
    public String toString() {
        return isUsable()
                ? state + ": " + deviceName + " (" + deviceType + ", Vulkan " + apiVersion + ")"
                : state + ": " + detail;
    }
}
