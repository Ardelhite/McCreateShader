package com.imperialarchitects.mccreateshader.shader.glsl;

import com.imperialarchitects.mccreateshader.core.GLCapabilities;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Patches GLSL shader sources for OpenGL 4.1 compatibility (macOS).
 *
 * Shader packs often target GL 4.3+ with features unavailable on macOS:
 * - Compute shaders (GL 4.3) → removed with warning
 * - SSBO (GL 4.3) → converted to UBO where possible
 * - imageLoad/imageStore (GL 4.2) → texture fetches
 * - layout(binding=N) on non-UBO (GL 4.2) → explicit binding calls
 *
 * This patcher enables BSL, Complementary, SEUS Renewed, and similar
 * popular packs to work on macOS with graceful degradation.
 */
public final class GlslPatcher {

    private static final Logger LOGGER = LogUtils.getLogger();

    // Patterns for detecting GL 4.3+ features
    private static final Pattern VERSION_PATTERN = Pattern.compile(
            "#version\\s+(\\d+)(\\s+\\w+)?");

    private static final Pattern SSBO_PATTERN = Pattern.compile(
            "layout\\s*\\([^)]*\\bstd430\\b[^)]*\\)\\s*buffer\\s+(\\w+)");

    private static final Pattern IMAGE_DECL_PATTERN = Pattern.compile(
            "layout\\s*\\([^)]*\\)\\s*uniform\\s+(image\\w+)\\s+(\\w+)");

    private static final Pattern IMAGE_STORE_PATTERN = Pattern.compile(
            "imageStore\\s*\\(");

    private static final Pattern IMAGE_LOAD_PATTERN = Pattern.compile(
            "imageLoad\\s*\\(");

    private static final Pattern BINDING_LAYOUT_PATTERN = Pattern.compile(
            "layout\\s*\\(\\s*binding\\s*=\\s*(\\d+)\\s*\\)\\s*uniform\\s+(?!\\w+\\s*\\{)");

    private GlslPatcher() {}

    /**
     * Patch a GLSL source for GL 4.1 compatibility.
     *
     * @param source   the GLSL source
     * @param fileName shader file name (for logging)
     * @return patched source and a list of warnings
     */
    public static PatchResult patch(String source, String fileName) {
        if (!GLCapabilities.isMacOSConstrained()) {
            // No patching needed on platforms with GL 4.3+
            return new PatchResult(source, List.of());
        }

        List<String> warnings = new ArrayList<>();
        String patched = source;

        // 1. Downgrade #version if needed
        patched = patchVersion(patched, fileName, warnings);

        // 2. Convert SSBO (std430 buffer) to UBO (std140 uniform)
        patched = patchSSBO(patched, fileName, warnings);

        // 3. Handle image load/store
        patched = patchImageOps(patched, fileName, warnings);

        // 4. Remove binding= from non-block uniforms (GL 4.2 feature)
        patched = patchBindingLayout(patched, fileName, warnings);

        return new PatchResult(patched, warnings);
    }

    /**
     * Check if a shader source is a compute shader (incompatible with GL 4.1).
     */
    public static boolean isComputeShader(String source) {
        return source.contains("layout") && source.contains("local_size");
    }

    /**
     * Downgrade #version 430/450/etc. to 410.
     */
    private static String patchVersion(String source, String fileName, List<String> warnings) {
        Matcher matcher = VERSION_PATTERN.matcher(source);
        if (matcher.find()) {
            int version = Integer.parseInt(matcher.group(1));
            String profile = matcher.group(2) != null ? matcher.group(2) : "";

            if (version > 410) {
                warnings.add(String.format("%s: GLSL version %d → 410%s", fileName, version, profile));
                return matcher.replaceFirst("#version 410" + profile);
            }
        }
        return source;
    }

    /**
     * Convert SSBO (std430 buffer blocks) to UBO (std140 uniform blocks).
     * Note: std140 has stricter alignment rules, so this is a best-effort conversion.
     */
    private static String patchSSBO(String source, String fileName, List<String> warnings) {
        Matcher matcher = SSBO_PATTERN.matcher(source);
        if (matcher.find()) {
            warnings.add(String.format("%s: SSBO '%s' converted to UBO (std140). Data alignment may differ.",
                    fileName, matcher.group(1)));

            // Replace std430 buffer → std140 uniform
            String patched = source.replaceAll(
                    "layout\\s*\\(([^)]*)\\bstd430\\b([^)]*)\\)\\s*buffer\\b",
                    "layout($1std140$2) uniform");
            return patched;
        }
        return source;
    }

    /**
     * Handle image load/store operations.
     * Replace image uniforms with sampler uniforms and imageLoad with texelFetch.
     */
    private static String patchImageOps(String source, String fileName, List<String> warnings) {
        if (IMAGE_STORE_PATTERN.matcher(source).find()) {
            warnings.add(String.format("%s: imageStore() calls found — output will be discarded (GL 4.1 limitation)",
                    fileName));
            // Comment out imageStore calls (they become no-ops)
            source = source.replaceAll("imageStore\\s*\\(([^;]+);",
                    "// [MCCS GL41] imageStore($1; // disabled");
        }

        if (IMAGE_LOAD_PATTERN.matcher(source).find()) {
            warnings.add(String.format("%s: imageLoad() converted to texelFetch()", fileName));
            // Replace imageLoad(img, coord) with texelFetch(img, coord, 0)
            source = source.replaceAll("imageLoad\\s*\\(\\s*(\\w+)\\s*,\\s*([^)]+)\\)",
                    "texelFetch($1, $2, 0)");
        }

        // Convert image uniform declarations to sampler declarations
        Matcher imageMatcher = IMAGE_DECL_PATTERN.matcher(source);
        if (imageMatcher.find()) {
            source = imageMatcher.replaceAll(match -> {
                String imageType = match.group(1);
                String name = match.group(2);
                String samplerType = imageTyToSamplerType(imageType);
                warnings.add(String.format("%s: %s %s → %s %s", fileName, imageType, name, samplerType, name));
                return "uniform " + samplerType + " " + name;
            });
        }

        return source;
    }

    /**
     * Remove binding= layout qualifiers from non-block uniforms.
     * GL 4.2+ feature; on 4.1 we handle binding via glUniform1i after linking.
     */
    private static String patchBindingLayout(String source, String fileName, List<String> warnings) {
        Matcher matcher = BINDING_LAYOUT_PATTERN.matcher(source);
        if (matcher.find()) {
            warnings.add(String.format("%s: Removed layout(binding=N) from sampler uniforms (GL 4.1)", fileName));
            source = matcher.replaceAll("uniform ");
        }
        return source;
    }

    /**
     * Map image types to corresponding sampler types.
     */
    private static String imageTyToSamplerType(String imageType) {
        return switch (imageType) {
            case "image2D" -> "sampler2D";
            case "iimage2D" -> "isampler2D";
            case "uimage2D" -> "usampler2D";
            case "image3D" -> "sampler3D";
            case "imageCube" -> "samplerCube";
            case "image2DArray" -> "sampler2DArray";
            default -> "sampler2D";
        };
    }

    /**
     * Result of patching a shader source.
     */
    public record PatchResult(String source, List<String> warnings) {
        public boolean hasWarnings() {
            return !warnings.isEmpty();
        }
    }
}
