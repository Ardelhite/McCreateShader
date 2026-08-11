package com.novacraftshader.diagnostics;

/**
 * One message from the Vulkan debug messenger, in the shape it is written to
 * {@code validation.jsonl}.
 *
 * <p>Fields follow the project plan section 11.5: enough context to tell two
 * occurrences of the same message ID apart, and to tie a message back to the
 * frame and test scene that produced it.
 *
 * @param severity   VERBOSE, INFO, WARNING or ERROR
 * @param types      GENERAL, VALIDATION, PERFORMANCE, as reported
 * @param messageId  the {@code VUID-...} name, when the layer supplies one
 * @param messageIdNumber the numeric message ID
 * @param message    the layer's own text
 * @param objects    Vulkan objects the layer named, formatted for reading
 * @param frame      renderer frame counter, or -1 outside a frame
 * @param thread     the thread the callback arrived on
 * @param scene      the active test scene, or null outside a test
 */
public record ValidationMessage(
        String severity,
        String types,
        String messageId,
        int messageIdNumber,
        String message,
        String objects,
        long frame,
        String thread,
        String scene
) {

    /**
     * Whether the layer is complaining about this code.
     *
     * <p>Severity alone is not enough. The loader emits GENERAL messages about
     * the machine it is running on -- a stale ICD manifest pointing at a driver
     * that is not installed, for instance -- at ERROR severity, and those say
     * nothing about whether the Vulkan calls here are correct. Counting them
     * failed a run whose compute results were perfect and whose validation
     * output was otherwise clean.
     *
     * <p>So a failure is a VALIDATION or PERFORMANCE message at WARNING or
     * ERROR severity. Environment noise is still recorded, just not fatal.
     */
    public boolean isFailure() {
        if (!"ERROR".equals(severity) && !"WARNING".equals(severity)) {
            return false;
        }
        return types != null
                && (types.contains("VALIDATION") || types.contains("PERFORMANCE"));
    }

    /** Whether this describes the environment rather than the calls made. */
    public boolean isEnvironmental() {
        return !isFailure() && ("ERROR".equals(severity) || "WARNING".equals(severity));
    }
}
