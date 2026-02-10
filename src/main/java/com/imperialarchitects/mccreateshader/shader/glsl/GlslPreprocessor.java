package com.imperialarchitects.mccreateshader.shader.glsl;

import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * GLSL preprocessor for shader pack sources.
 * Handles directives that standard GLSL compilers don't support natively
 * but are commonly used by shader packs (OptiFine/Iris convention).
 *
 * Supported directives:
 * - #include "path" — file inclusion (resolves relative to shader pack root)
 * - #define injection — injects mod-provided constants before shader source
 * - Circular include detection
 */
public final class GlslPreprocessor {

    private static final Logger LOGGER = LogUtils.getLogger();

    private static final Pattern INCLUDE_PATTERN = Pattern.compile(
            "^\\s*#include\\s+\"([^\"]+)\"", Pattern.MULTILINE);

    private static final int MAX_INCLUDE_DEPTH = 32;

    private final Path shaderPackRoot;
    private final Map<String, String> defines;

    /**
     * @param shaderPackRoot root directory of the shader pack
     * @param defines        map of constant name → value to inject
     */
    public GlslPreprocessor(Path shaderPackRoot, Map<String, String> defines) {
        this.shaderPackRoot = shaderPackRoot;
        this.defines = defines != null ? defines : Collections.emptyMap();
    }

    /**
     * Process a shader source file.
     *
     * @param source    the raw GLSL source
     * @param filePath  path of the source file (for include resolution)
     * @return processed GLSL source with includes resolved and defines injected
     */
    public String process(String source, String filePath) {
        // Inject defines after the #version directive
        source = injectDefines(source);

        // Resolve includes
        Set<String> included = new HashSet<>();
        included.add(filePath);
        source = resolveIncludes(source, filePath, included, 0);

        return source;
    }

    /**
     * Inject #define constants after the #version line.
     */
    private String injectDefines(String source) {
        if (defines.isEmpty()) return source;

        StringBuilder defineBlock = new StringBuilder();
        defineBlock.append("\n// === McCreateShader injected defines ===\n");
        for (Map.Entry<String, String> entry : defines.entrySet()) {
            defineBlock.append("#define ").append(entry.getKey()).append(" ").append(entry.getValue()).append("\n");
        }
        defineBlock.append("// === End injected defines ===\n\n");

        // Find the #version line and insert after it
        int versionEnd = findVersionLineEnd(source);
        if (versionEnd >= 0) {
            return source.substring(0, versionEnd) + defineBlock + source.substring(versionEnd);
        }

        // No #version found, prepend
        return defineBlock + source;
    }

    /**
     * Recursively resolve #include directives.
     */
    private String resolveIncludes(String source, String currentFile,
                                   Set<String> included, int depth) {
        if (depth > MAX_INCLUDE_DEPTH) {
            LOGGER.error("Maximum include depth ({}) exceeded in {}", MAX_INCLUDE_DEPTH, currentFile);
            return source;
        }

        Matcher matcher = INCLUDE_PATTERN.matcher(source);
        StringBuilder result = new StringBuilder();
        int lastEnd = 0;

        while (matcher.find()) {
            result.append(source, lastEnd, matcher.start());
            String includePath = matcher.group(1);

            // Resolve include path
            Path resolvedPath;
            if (includePath.startsWith("/")) {
                // Absolute path — resolve relative to shaderPackRoot (OptiFine/Iris convention)
                resolvedPath = shaderPackRoot.resolve(includePath.substring(1)).normalize();
            } else {
                // Relative path — resolve relative to current file's directory
                Path currentDir = shaderPackRoot.resolve(currentFile).getParent();
                if (currentDir != null) {
                    resolvedPath = currentDir.resolve(includePath).normalize();
                } else {
                    resolvedPath = shaderPackRoot.resolve(includePath).normalize();
                }
            }

            String relativePath = shaderPackRoot.relativize(resolvedPath).toString();

            if (included.contains(relativePath)) {
                LOGGER.warn("Circular include detected: {} in {}", includePath, currentFile);
                result.append("// Circular include skipped: ").append(includePath).append("\n");
            } else {
                try {
                    String includeSource = Files.readString(resolvedPath);
                    included.add(relativePath);

                    result.append("// === Begin include: ").append(includePath).append(" ===\n");
                    result.append(resolveIncludes(includeSource, relativePath, included, depth + 1));
                    result.append("\n// === End include: ").append(includePath).append(" ===\n");
                    // Allow the same file to be included from other branches
                    // (only true circular includes within the same chain should be blocked)
                    included.remove(relativePath);
                } catch (IOException e) {
                    LOGGER.warn("Failed to include '{}' from {}: {}", includePath, currentFile, e.getMessage());
                    result.append("// Include not found: ").append(includePath).append("\n");
                }
            }

            lastEnd = matcher.end();
        }

        result.append(source, lastEnd, source.length());
        return result.toString();
    }

    /**
     * Find the end of the #version line (including newline).
     */
    private static int findVersionLineEnd(String source) {
        int idx = source.indexOf("#version");
        if (idx < 0) return -1;

        int newline = source.indexOf('\n', idx);
        return newline >= 0 ? newline + 1 : source.length();
    }

    /**
     * Create standard defines for McCreateShader shader packs.
     */
    public static Map<String, String> createStandardDefines(int shadowMapRes, boolean hasShadows) {
        Map<String, String> defines = new LinkedHashMap<>();
        defines.put("MC_VERSION", "12001");
        defines.put("MC_GL_VERSION", "410");
        defines.put("MC_OS_MAC", "");
        defines.put("MCCS_SHADER_MOD", "1");
        defines.put("SHADOW_MAP_RESOLUTION", String.valueOf(shadowMapRes));
        if (!hasShadows) {
            defines.put("MCCS_NO_SHADOWS", "1");
        }
        return defines;
    }
}
