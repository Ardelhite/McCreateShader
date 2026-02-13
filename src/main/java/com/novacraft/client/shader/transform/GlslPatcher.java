package com.novacraft.client.shader.transform;

import com.novacraft.client.render.backend.GLCapabilities;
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

        // 0. Upgrade old GLSL versions to 150 core (macOS requires core profile >= 150)
        patched = patchLegacyVersion(patched, fileName, warnings);

        // 1. Downgrade #version if needed (versions > 410)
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
     * Upgrade GLSL versions below 150 to 410 with full compatibility layer.
     * macOS core profile only supports GLSL >= 150.
     * We use 410 because it supports layout(location=N) for outputs.
     *
     * Patches applied:
     * - varying → in/out, attribute → in
     * - texture2D/texture3D/shadow2D → texture
     * - gl_FragData[N] → layout(location=N) out vec4
     * - gl_FragColor → out vec4
     * - gl_Vertex, gl_Normal, gl_Color, etc. → #define to mccs_ prefixed declarations
     * - gl_ModelViewMatrix, gl_ProjectionMatrix, etc. → uniform declarations
     * - ftransform() → function definition
     */
    private static String patchLegacyVersion(String source, String fileName, List<String> warnings) {
        Matcher matcher = VERSION_PATTERN.matcher(source);
        if (!matcher.find()) return source;

        int version = Integer.parseInt(matcher.group(1));
        if (version >= 150) return source;

        boolean isFragment = fileName.endsWith(".fsh");
        boolean isVertex = fileName.endsWith(".vsh");

        warnings.add(String.format("%s: GLSL %d → 410 (core profile compat patch)", fileName, version));

        // Upgrade version to 410 (supports layout(location=N))
        String patched = matcher.replaceFirst("#version 410");

        // varying → in (fragment) or out (vertex)
        if (isFragment) {
            patched = patched.replaceAll("\\bvarying\\b", "in");
        } else if (isVertex) {
            patched = patched.replaceAll("\\bvarying\\b", "out");
            patched = patched.replaceAll("\\battribute\\b", "in");
        }

        // Rename 'texture' sampler uniform to 'gtexture' to avoid conflict
        // with the built-in texture() function after texture2D→texture replacement.
        // Must happen BEFORE texture2D→texture rename.
        if (patched.contains("uniform") && Pattern.compile("uniform\\s+sampler\\w+\\s+texture\\s*[;,]").matcher(patched).find()) {
            // Rename variable uses of 'texture' (NOT function calls: exclude those followed by '(')
            patched = patched.replaceAll("\\btexture\\b(?!\\s*\\()(?![23]D)(?!Lod)(?!Grad)(?!Cube)", "gtexture");
        }

        // texture2D/texture3D → texture (the built-in function in GLSL 150+)
        patched = patched.replaceAll("\\btexture2D\\b", "texture");
        patched = patched.replaceAll("\\btexture3D\\b", "texture");
        patched = patched.replaceAll("\\btexture2DLod\\b", "textureLod");
        patched = patched.replaceAll("\\btexture3DLod\\b", "textureLod");
        // Do NOT replace shadow2D → texture (return type differs: vec4 vs float).
        // Instead, provide a wrapper function in the compatibility layer.

        // gl_FragData[N] and gl_FragColor → declared output variables
        if (isFragment) {
            patched = patchFragData(patched);
            patched = patchFragColor(patched);
        }

        // Inject compatibility layer for removed built-in variables
        patched = injectCompatibilityLayer(patched, isVertex, isFragment);

        return patched;
    }

    /**
     * Inject compatibility declarations for GLSL 130 built-in variables
     * that don't exist in core profile.
     */
    private static String injectCompatibilityLayer(String source, boolean isVertex, boolean isFragment) {
        StringBuilder compat = new StringBuilder();
        compat.append("\n// === MCCS GLSL 130 → 410 compatibility layer ===\n");

        boolean needsMVPMatrix = source.contains("gl_ModelViewProjectionMatrix") || source.contains("ftransform");
        boolean needsMVMatrix = source.contains("gl_ModelViewMatrix") || source.contains("ftransform");
        boolean needsProjMatrix = source.contains("gl_ProjectionMatrix") || source.contains("ftransform");

        // Matrix uniforms (used in both vertex and fragment shaders)
        if (needsMVMatrix) {
            compat.append("#define gl_ModelViewMatrix mccs_ModelViewMatrix\n");
            compat.append("uniform mat4 mccs_ModelViewMatrix;\n");
        }
        if (needsProjMatrix) {
            compat.append("#define gl_ProjectionMatrix mccs_ProjectionMatrix\n");
            compat.append("uniform mat4 mccs_ProjectionMatrix;\n");
        }
        if (needsMVPMatrix) {
            compat.append("#define gl_ModelViewProjectionMatrix mccs_ModelViewProjectionMatrix\n");
            compat.append("uniform mat4 mccs_ModelViewProjectionMatrix;\n");
        }
        if (source.contains("gl_NormalMatrix")) {
            compat.append("#define gl_NormalMatrix mccs_NormalMatrix\n");
            compat.append("uniform mat3 mccs_NormalMatrix;\n");
        }
        if (source.contains("gl_TextureMatrix")) {
            compat.append("#define gl_TextureMatrix mccs_TextureMatrix\n");
            compat.append("uniform mat4 mccs_TextureMatrix[8];\n");
        }

        // Vertex attributes (only in vertex shaders)
        if (isVertex) {
            if (source.contains("gl_Vertex") || source.contains("ftransform")) {
                compat.append("#define gl_Vertex mccs_Vertex\n");
                compat.append("in vec4 mccs_Vertex;\n");
            }
            if (source.contains("gl_Normal")) {
                compat.append("#define gl_Normal mccs_Normal\n");
                compat.append("in vec3 mccs_Normal;\n");
            }
            if (source.contains("gl_Color")) {
                compat.append("#define gl_Color mccs_Color\n");
                compat.append("in vec4 mccs_Color;\n");
            }
            if (source.contains("gl_MultiTexCoord0")) {
                compat.append("#define gl_MultiTexCoord0 mccs_MultiTexCoord0\n");
                compat.append("in vec4 mccs_MultiTexCoord0;\n");
            }
            if (source.contains("gl_MultiTexCoord1")) {
                compat.append("#define gl_MultiTexCoord1 mccs_MultiTexCoord1\n");
                compat.append("in vec4 mccs_MultiTexCoord1;\n");
            }

            // ftransform() replacement
            if (source.contains("ftransform")) {
                compat.append("vec4 ftransform() { return mccs_ModelViewProjectionMatrix * mccs_Vertex; }\n");
            }
        }

        // Fragment shader: gl_Color is a built-in varying in compat, needs declaration
        if (isFragment && source.contains("gl_Color")) {
            compat.append("#define gl_Color mccs_Color_frag\n");
            compat.append("in vec4 mccs_Color_frag;\n");
        }

        // gl_Fog struct (compatibility built-in for fog parameters)
        if (source.contains("gl_Fog")) {
            compat.append("#define gl_Fog mccs_Fog\n");
            compat.append("struct mccs_FogParameters { vec4 color; float density; float start; float end; float scale; };\n");
            compat.append("uniform mccs_FogParameters mccs_Fog;\n");
        }

        // shadow2D wrapper: returns vec4 for compatibility (modern texture() returns float)
        if (source.contains("shadow2D")) {
            compat.append("vec4 shadow2D(sampler2DShadow s, vec3 c) { return vec4(vec3(texture(s, c)), 1.0); }\n");
        }

        compat.append("// === End compatibility layer ===\n\n");

        // Only inject if we have something to inject (more than just the comment wrappers)
        if (compat.length() < 100) return source;

        // Insert after #version line
        int versionEnd = source.indexOf('\n', source.indexOf("#version"));
        if (versionEnd < 0) return source;
        versionEnd++;

        return source.substring(0, versionEnd) + compat + source.substring(versionEnd);
    }

    /**
     * Maximum fragment output locations supported by our scene FBO.
     * The scene FBO has 4 color attachments (GL_COLOR_ATTACHMENT0..3).
     * Outputs beyond this are declared as regular variables to prevent
     * GL_INVALID_OPERATION on macOS Metal, which rejects draw calls when
     * a declared output location has no corresponding drawBuffer entry.
     */
    private static final int MAX_FBO_COLOR_ATTACHMENTS = 4;

    /**
     * Replace gl_FragData[N] with declared output variables.
     *
     * For indices 0..3: layout(location=N) out vec4 (real fragment outputs)
     * For indices 4+:   plain vec4 (writes silently discarded, prevents compile errors)
     *
     * This handles shader packs that use gl_FragData[4+] inside #ifdef blocks:
     * the patcher sees all indices in the raw source (before GLSL preprocessing),
     * so we must declare variables for all indices even if the runtime code path
     * doesn't use them.
     */
    private static String patchFragData(String source) {
        Pattern fragDataPattern = Pattern.compile("gl_FragData\\[(\\d+)\\]");
        Matcher m = fragDataPattern.matcher(source);
        int maxIndex = -1;
        while (m.find()) {
            int idx = Integer.parseInt(m.group(1));
            if (idx > maxIndex) maxIndex = idx;
        }
        if (maxIndex < 0) return source;

        // Build output declarations
        StringBuilder decls = new StringBuilder();
        decls.append("\n/* MCCS compat: gl_FragData replacement */\n");
        for (int i = 0; i <= maxIndex; i++) {
            if (i < MAX_FBO_COLOR_ATTACHMENTS) {
                // Real fragment output → writes to FBO color attachment
                decls.append("layout(location = ").append(i).append(") out vec4 mccs_fragData").append(i).append(";\n");
            } else {
                // Overflow: no FBO attachment at this index.
                // Declare as regular variable so gl_FragData[N] references compile,
                // but writes are silently discarded (not a fragment output).
                decls.append("vec4 mccs_fragData").append(i).append("; // overflow: no FBO attachment\n");
            }
        }

        // Insert after #version line
        int versionEnd = source.indexOf('\n', source.indexOf("#version"));
        if (versionEnd < 0) versionEnd = 0;
        else versionEnd++;

        String result = source.substring(0, versionEnd) + decls + source.substring(versionEnd);

        // Replace gl_FragData[N] → mccs_fragDataN
        for (int i = 0; i <= maxIndex; i++) {
            result = result.replace("gl_FragData[" + i + "]", "mccs_fragData" + i);
        }

        return result;
    }

    /**
     * Replace gl_FragColor with a declared output variable.
     */
    private static String patchFragColor(String source) {
        if (!source.contains("gl_FragColor")) return source;

        String decl = "\n/* MCCS compat: gl_FragColor replacement */\nout vec4 mccs_fragColor;\n";

        int versionEnd = source.indexOf('\n', source.indexOf("#version"));
        if (versionEnd < 0) versionEnd = 0;
        else versionEnd++;

        String result = source.substring(0, versionEnd) + decl + source.substring(versionEnd);
        result = result.replace("gl_FragColor", "mccs_fragColor");

        return result;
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
