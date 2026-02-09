package com.imperialarchitects.mccreateshader.core;

import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.Locale;

/**
 * Detects OS, CPU architecture, and GPU information.
 * Used to gate platform-specific optimizations (Apple Silicon, etc.).
 */
public final class PlatformDetector {

    private static final Logger LOGGER = LogUtils.getLogger();

    public enum OS { MACOS, WINDOWS, LINUX, UNKNOWN }
    public enum Arch { AARCH64, X86_64, UNKNOWN }

    private static OS detectedOS;
    private static Arch detectedArch;
    private static boolean appleSilicon;
    private static int performanceCores = -1;
    private static int efficiencyCores = -1;

    private PlatformDetector() {}

    public static void detect() {
        detectedOS = detectOS();
        detectedArch = detectArch();
        appleSilicon = (detectedOS == OS.MACOS && detectedArch == Arch.AARCH64);

        if (appleSilicon) {
            detectAppleSiliconCores();
        }

        LOGGER.info("Platform: OS={}, Arch={}, AppleSilicon={}", detectedOS, detectedArch, appleSilicon);
        if (appleSilicon) {
            LOGGER.info("Apple Silicon cores: P={}, E={}", performanceCores, efficiencyCores);
        }
    }

    private static OS detectOS() {
        String osName = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (osName.contains("mac") || osName.contains("darwin")) return OS.MACOS;
        if (osName.contains("win")) return OS.WINDOWS;
        if (osName.contains("linux") || osName.contains("nux")) return OS.LINUX;
        return OS.UNKNOWN;
    }

    private static Arch detectArch() {
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        if (arch.contains("aarch64") || arch.contains("arm64")) return Arch.AARCH64;
        if (arch.contains("amd64") || arch.contains("x86_64") || arch.contains("x64")) return Arch.X86_64;
        return Arch.UNKNOWN;
    }

    private static void detectAppleSiliconCores() {
        performanceCores = readSysctl("hw.perflevel0.logicalcpu_max");
        efficiencyCores = readSysctl("hw.perflevel1.logicalcpu_max");

        if (performanceCores <= 0) {
            // Fallback: assume half and half
            int total = Runtime.getRuntime().availableProcessors();
            performanceCores = total / 2;
            efficiencyCores = total - performanceCores;
        }
    }

    private static int readSysctl(String key) {
        try {
            Process process = new ProcessBuilder("sysctl", "-n", key)
                    .redirectErrorStream(true)
                    .start();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
                String line = reader.readLine();
                process.waitFor();
                if (line != null && !line.isEmpty()) {
                    return Integer.parseInt(line.trim());
                }
            }
        } catch (Exception e) {
            LOGGER.debug("Failed to read sysctl key '{}': {}", key, e.getMessage());
        }
        return -1;
    }

    public static OS getOS() { return detectedOS; }
    public static Arch getArch() { return detectedArch; }
    public static boolean isAppleSilicon() { return appleSilicon; }
    public static boolean isMacOS() { return detectedOS == OS.MACOS; }
    public static boolean isWindows() { return detectedOS == OS.WINDOWS; }
    public static boolean isLinux() { return detectedOS == OS.LINUX; }
    public static int getPerformanceCores() { return performanceCores; }
    public static int getEfficiencyCores() { return efficiencyCores; }
}
