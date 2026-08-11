package com.novacraftshader.platform;

import com.novacraftshader.capability.ApiVersion;
import org.lwjgl.system.Configuration;
import org.lwjgl.vulkan.VK;

import java.util.ArrayList;
import java.util.List;

/**
 * Loads the Vulkan implementation and records every attempt it made.
 *
 * <p>LWJGL binds Vulkan lazily: the first touch of a {@code VK} class runs a
 * static initializer that calls {@code VK.create()}. If that throws, the JVM
 * marks the class permanently unusable and every later reference fails with
 * {@code NoClassDefFoundError} instead of the original cause. On a machine with
 * no Vulkan at all -- which is the normal state of a stock macOS install -- that
 * would leave nothing to diagnose.
 *
 * <p>So this class takes over initialization before any {@code VK} class is
 * touched, drives the attempts itself, and turns a total failure into a
 * reportable result rather than a poisoned class.
 */
final class VulkanLoader {

    /** Marker used in the report for LWJGL's own search order. */
    private static final String DEFAULT_LABEL = "<lwjgl default search order>";

    private static Result cached;

    private VulkanLoader() {}

    /**
     * The outcome of loading Vulkan.
     *
     * @param loaded          whether a library loaded
     * @param resolvedLibrary the library that loaded, or null
     * @param attempts        every attempt made, in order
     * @param instanceVersion packed instance API version, or 0
     */
    record Result(
            boolean loaded,
            String resolvedLibrary,
            List<NativeLibraryPlan.LoadAttempt> attempts,
            int instanceVersion
    ) {
        ApiVersion apiVersion() {
            return loaded ? ApiVersion.decode(instanceVersion) : ApiVersion.NONE;
        }
    }

    /**
     * Load Vulkan, trying LWJGL's default search order first and then each
     * fallback in turn. The result is cached because {@code VK} is a
     * process-wide singleton.
     *
     * @param fallbackLibraries platform-specific names to try if the default
     *                          search order comes up empty
     */
    static synchronized Result load(List<String> fallbackLibraries) {
        if (cached != null) {
            return cached;
        }

        List<NativeLibraryPlan.LoadAttempt> attempts = new ArrayList<>();

        // Must happen before the first VK class touch, or LWJGL's static
        // initializer wins the race and we lose the failure reason.
        Configuration.VULKAN_EXPLICIT_INIT.set(true);

        // LWJGL's default order already knows to try the MoltenVK it bundles on
        // macOS and the system loader on Windows and Linux, so it goes first.
        Result result = attempt(null, DEFAULT_LABEL, attempts);

        for (String library : fallbackLibraries) {
            if (result != null) {
                break;
            }
            result = attempt(library, library, attempts);
        }

        cached = result != null ? result : new Result(false, null, List.copyOf(attempts), 0);
        return cached;
    }

    /**
     * Try one library. Returns null on failure, having recorded why.
     *
     * @param library the library name, or null for LWJGL's default order
     * @param label   how this attempt appears in the report
     */
    private static Result attempt(String library,
                                  String label,
                                  List<NativeLibraryPlan.LoadAttempt> attempts) {
        try {
            if (library == null) {
                VK.create();
            } else {
                VK.create(library);
            }

            int version = VK.getInstanceVersionSupported();
            attempts.add(new NativeLibraryPlan.LoadAttempt(
                    label, true, "loaded, instance API " + ApiVersion.decode(version)));
            return new Result(true, label, List.copyOf(attempts), version);

        } catch (Throwable t) {
            // Throwable rather than Exception: a missing native surfaces as
            // UnsatisfiedLinkError, and a half-initialized dependency as
            // ExceptionInInitializerError. Neither may escape.
            attempts.add(new NativeLibraryPlan.LoadAttempt(label, false, describe(t)));
            discard();
            return null;
        }
    }

    /** Drop any partial state so the next attempt starts clean. */
    private static void discard() {
        try {
            VK.destroy();
        } catch (Throwable ignored) {
            // Nothing was created, which is the common case here.
        }
    }

    /** Flatten an exception chain into one line for the report. */
    private static String describe(Throwable t) {
        StringBuilder sb = new StringBuilder();
        for (Throwable current = t; current != null; current = current.getCause()) {
            if (!sb.isEmpty()) {
                sb.append(" <- ");
            }
            sb.append(current.getClass().getSimpleName());
            if (current.getMessage() != null) {
                sb.append(": ").append(current.getMessage());
            }
            if (current.getCause() == current) {
                break;
            }
        }
        return sb.toString();
    }
}
