package com.novacraftshader.platform;

import java.util.List;

/**
 * Where a platform expects to find its Vulkan implementation, and what actually
 * happened when it looked.
 *
 * <p>Recorded verbatim into the capability report. When a user reports "Vulkan
 * did not start", this is the part that says which files were tried and in what
 * order, rather than leaving them with a bare initialization failure.
 *
 * @param description     what this platform relies on, in one line
 * @param candidates      library names in the order they are attempted
 * @param bundledWithMod  whether the mod ships the implementation itself
 * @param resolvedLibrary the library that actually loaded, or null
 * @param attempts        one entry per attempt, successful or not
 */
public record NativeLibraryPlan(
        String description,
        List<String> candidates,
        boolean bundledWithMod,
        String resolvedLibrary,
        List<LoadAttempt> attempts
) {

    public NativeLibraryPlan {
        candidates = List.copyOf(candidates);
        attempts = List.copyOf(attempts);
    }

    /**
     * A single attempt at loading a Vulkan implementation.
     *
     * @param library the library name that was tried
     * @param success whether it loaded
     * @param detail  the failure text, or a note on success
     */
    public record LoadAttempt(String library, boolean success, String detail) {
    }
}
