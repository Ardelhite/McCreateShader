package com.novacraftshader.core;

import java.util.ArrayList;
import java.util.List;

/**
 * Chooses a physical device, and records why every candidate won or lost.
 *
 * <p>Two rules from the project plan section 6 shape this:
 *
 * <ul>
 *   <li>Mandatory requirements are separated from scoring. During the compute
 *       phase a graphics queue and presentation support are not required, so an
 *       integrated GPU that can only compute is not thrown out.</li>
 *   <li>Every decision is recorded. "No suitable GPU found" is useless on
 *       someone else's machine; "device 0 rejected: no compute queue" is not.</li>
 * </ul>
 */
public final class PhysicalDeviceSelector {

    private final Requirements requirements;

    public PhysicalDeviceSelector(Requirements requirements) {
        this.requirements = requirements;
    }

    /**
     * What a device must be able to do to be considered at all.
     *
     * @param computeQueue  require a queue family with the compute bit
     * @param graphicsQueue require a queue family with the graphics bit
     * @param extensions    device extensions that must all be present
     */
    public record Requirements(boolean computeQueue,
                               boolean graphicsQueue,
                               List<String> extensions) {

        public Requirements {
            extensions = List.copyOf(extensions);
        }

        /** What the compute phase needs: a compute queue, and nothing else. */
        public static Requirements compute() {
            return new Requirements(true, false, List.of());
        }
    }

    /**
     * One candidate's outcome.
     *
     * @param index    position in the enumeration
     * @param name     the device name
     * @param eligible whether it met every mandatory requirement
     * @param score    its ranking score, or 0 when ineligible
     * @param reason   why it was rejected, or what earned its score
     */
    public record Candidate(int index, String name, boolean eligible, int score, String reason) {
    }

    /**
     * The result of a selection pass.
     *
     * @param selected   the chosen device, or null when none qualified
     * @param reason     why that device won, or why nothing did
     * @param candidates every device considered, in enumeration order
     */
    public record Selection(PhysicalDeviceInfo selected,
                            String reason,
                            List<Candidate> candidates) {

        public Selection {
            candidates = List.copyOf(candidates);
        }

        public boolean hasDevice() {
            return selected != null;
        }
    }

    /** Rank the given devices and pick the best eligible one. */
    public Selection select(List<PhysicalDeviceInfo> devices) {
        if (devices.isEmpty()) {
            return new Selection(null,
                    "The Vulkan instance reported no physical devices.", List.of());
        }

        List<Candidate> candidates = new ArrayList<>(devices.size());
        PhysicalDeviceInfo best = null;
        int bestScore = Integer.MIN_VALUE;

        for (PhysicalDeviceInfo device : devices) {
            String rejection = rejectionReason(device);
            if (rejection != null) {
                candidates.add(new Candidate(device.index(), device.name(), false, 0, rejection));
                continue;
            }

            int score = score(device);
            candidates.add(new Candidate(device.index(), device.name(), true, score,
                    "Eligible: " + device.type() + ", "
                            + (device.deviceLocalMemoryBytes() / (1024 * 1024)) + " MiB device-local"));

            if (score > bestScore) {
                bestScore = score;
                best = device;
            }
        }

        if (best == null) {
            return new Selection(null,
                    "No device met the requirements. See candidates for per-device reasons.",
                    candidates);
        }

        return new Selection(best,
                "Selected device " + best.index() + " (" + best.name() + ") with score "
                        + bestScore + ".",
                candidates);
    }

    /** Why this device cannot be used, or null if it can. */
    private String rejectionReason(PhysicalDeviceInfo device) {
        if (requirements.computeQueue() && !device.hasComputeQueue()) {
            return "No queue family reports the compute bit.";
        }
        if (requirements.graphicsQueue() && !device.hasGraphicsQueue()) {
            return "No queue family reports the graphics bit.";
        }
        for (String extension : requirements.extensions()) {
            if (!device.hasExtension(extension)) {
                return "Missing required device extension " + extension + ".";
            }
        }
        return null;
    }

    /**
     * Rank an eligible device.
     *
     * <p>Discrete GPUs win, but only by enough that a much larger integrated
     * GPU is still a reasonable second. Unified-memory devices such as Apple
     * Silicon report as integrated while being the only GPU present, so the
     * type bonus must never be large enough to matter when there is one
     * candidate.
     */
    private int score(PhysicalDeviceInfo device) {
        int score = switch (device.type()) {
            case "DISCRETE_GPU" -> 1000;
            case "INTEGRATED_GPU" -> 500;
            case "VIRTUAL_GPU" -> 100;
            case "CPU" -> 10;
            default -> 0;
        };

        // One point per 256 MiB of device-local memory, capped so a large heap
        // cannot outweigh being the wrong kind of device entirely.
        score += (int) Math.min(400, device.deviceLocalMemoryBytes() / (256L * 1024 * 1024));

        // Newer devices get a nudge; later phases need 1.1 and 1.2 features.
        score += device.apiVersion().major() * 20 + device.apiVersion().minor() * 10;

        return score;
    }
}
