package com.novacraft.client.shader.pipeline;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;

/**
 * Represents a composite or deferred shader pass.
 * These are full-screen post-processing passes that read from the G-buffer
 * textures and write to color attachments.
 *
 * Pipeline stages (in order):
 *   deferred    → deferred1-15  (after gbuffers, before composite)
 *   composite   → composite1-15 (main post-processing)
 *   final                       (final tone-mapping and output)
 *
 * Each pass renders a full-screen quad and can read:
 *   colortex0-15, depthtex0-2, shadowtex0-1, shadowcolor0-1
 * And writes to specified color attachments.
 */
public final class CompositeProgram extends ShaderPass {

    /**
     * Composite pass stages.
     */
    public enum Stage {
        DEFERRED("deferred"),
        DEFERRED1("deferred1"), DEFERRED2("deferred2"), DEFERRED3("deferred3"),
        DEFERRED4("deferred4"), DEFERRED5("deferred5"), DEFERRED6("deferred6"),
        DEFERRED7("deferred7"),
        COMPOSITE("composite"),
        COMPOSITE1("composite1"), COMPOSITE2("composite2"), COMPOSITE3("composite3"),
        COMPOSITE4("composite4"), COMPOSITE5("composite5"), COMPOSITE6("composite6"),
        COMPOSITE7("composite7"),
        FINAL("final");

        private final String fileName;

        Stage(String fileName) {
            this.fileName = fileName;
        }

        public String getFileName() { return fileName; }
    }

    private final Stage stage;

    /** Which colortex indices this pass writes to, parsed from DRAWBUFFERS directive. */
    private int[] drawBufferIndices = {0}; // Default: write to colortex0 only

    /** Full-screen quad VAO for rendering. */
    private static int quadVao = 0;
    private static int quadVbo = 0;

    public CompositeProgram(Stage stage) {
        super(stage.getFileName());
        this.stage = stage;
    }

    /**
     * Set which colortex indices this pass writes to.
     * Parsed from the DRAWBUFFERS directive in the fragment shader source.
     */
    public void setDrawBufferIndices(int[] indices) {
        this.drawBufferIndices = indices;
    }

    /**
     * Parse the DRAWBUFFERS directive from a fragment shader source.
     * Format: /* DRAWBUFFERS:XYZ *&#47; where each digit is a colortex index.
     * E.g., DRAWBUFFERS:1 → fragment output 0 writes to colortex1.
     *       DRAWBUFFERS:12 → output 0 → colortex1, output 1 → colortex2.
     *
     * @param fragmentSource preprocessed fragment shader source
     * @return array of colortex indices, or {0} if no directive found
     */
    public static int[] parseDrawBuffers(String fragmentSource) {
        java.util.regex.Pattern pattern = java.util.regex.Pattern.compile(
                "/\\*\\s*DRAWBUFFERS\\s*:\\s*([0-9]+)\\s*\\*/");
        java.util.regex.Matcher m = pattern.matcher(fragmentSource);
        if (m.find()) {
            String digits = m.group(1);
            int[] result = new int[digits.length()];
            for (int i = 0; i < digits.length(); i++) {
                result[i] = digits.charAt(i) - '0';
            }
            return result;
        }
        return new int[]{0};
    }

    /**
     * Parse ALL DRAWBUFFERS directives and return the longest one (most outputs).
     * Gbuffers shaders often have multiple conditional DRAWBUFFERS directives:
     *   /* DRAWBUFFERS:0 *&#47;     (minimal case)
     *   /* DRAWBUFFERS:0361 *&#47;  (with normals/specular enabled)
     * The longest one covers the superset of all outputs, which is safe because
     * unused fragment outputs simply don't write to their target attachments.
     *
     * @param fragmentSource preprocessed fragment shader source
     * @return array of colortex indices for the longest directive, or {0} if none found
     */
    public static int[] parseDrawBuffersLongest(String fragmentSource) {
        java.util.regex.Pattern pattern = java.util.regex.Pattern.compile(
                "/\\*\\s*DRAWBUFFERS\\s*:\\s*([0-9]+)\\s*\\*/");
        java.util.regex.Matcher m = pattern.matcher(fragmentSource);
        String longestDigits = null;
        while (m.find()) {
            String digits = m.group(1);
            // Filter out indices > 7 (macOS GL 4.1 supports max 8 color attachments)
            boolean valid = true;
            for (int i = 0; i < digits.length(); i++) {
                if (digits.charAt(i) - '0' > 7) {
                    valid = false;
                    break;
                }
            }
            if (valid && (longestDigits == null || digits.length() > longestDigits.length())) {
                longestDigits = digits;
            }
        }
        if (longestDigits != null) {
            int[] result = new int[longestDigits.length()];
            for (int i = 0; i < longestDigits.length(); i++) {
                result[i] = longestDigits.charAt(i) - '0';
            }
            return result;
        }
        return new int[]{0};
    }

    /**
     * Render the full-screen quad for this composite pass.
     * The caller must have already called bind() and set all uniforms/textures.
     * The program remains bound after this call — caller is responsible for unbinding.
     */
    public void renderFullScreenQuad() {
        if (!isCompiled()) return;

        ensureQuadVao();
        org.lwjgl.opengl.GL30.glBindVertexArray(quadVao);
        GL11.glDrawArrays(GL11.GL_TRIANGLE_STRIP, 0, 4);
        org.lwjgl.opengl.GL30.glBindVertexArray(0);
    }

    /**
     * Create the full-screen quad VAO if not yet created.
     */
    private static void ensureQuadVao() {
        if (quadVao != 0) return;

        float[] vertices = {
                -1.0f, -1.0f, 0.0f, 0.0f,
                 1.0f, -1.0f, 1.0f, 0.0f,
                -1.0f,  1.0f, 0.0f, 1.0f,
                 1.0f,  1.0f, 1.0f, 1.0f,
        };

        quadVao = org.lwjgl.opengl.GL30.glGenVertexArrays();
        org.lwjgl.opengl.GL30.glBindVertexArray(quadVao);

        quadVbo = org.lwjgl.opengl.GL15.glGenBuffers();
        org.lwjgl.opengl.GL15.glBindBuffer(org.lwjgl.opengl.GL15.GL_ARRAY_BUFFER, quadVbo);
        org.lwjgl.opengl.GL15.glBufferData(org.lwjgl.opengl.GL15.GL_ARRAY_BUFFER, vertices, org.lwjgl.opengl.GL15.GL_STATIC_DRAW);

        // Position (xy) — attrib 0 maps to mccs_Vertex
        GL20.glVertexAttribPointer(0, 2, GL11.GL_FLOAT, false, 16, 0);
        GL20.glEnableVertexAttribArray(0);
        // TexCoord (uv) — attrib 1 (generic)
        GL20.glVertexAttribPointer(1, 2, GL11.GL_FLOAT, false, 16, 8);
        GL20.glEnableVertexAttribArray(1);
        // TexCoord (uv) — attrib 8 maps to mccs_MultiTexCoord0
        GL20.glVertexAttribPointer(8, 2, GL11.GL_FLOAT, false, 16, 8);
        GL20.glEnableVertexAttribArray(8);

        org.lwjgl.opengl.GL30.glBindVertexArray(0);
    }

    /**
     * Dispose the shared full-screen quad resources.
     */
    public static void disposeQuad() {
        if (quadVbo != 0) { org.lwjgl.opengl.GL15.glDeleteBuffers(quadVbo); quadVbo = 0; }
        if (quadVao != 0) { org.lwjgl.opengl.GL30.glDeleteVertexArrays(quadVao); quadVao = 0; }
    }

    public Stage getStage() { return stage; }
    public int[] getDrawBufferIndices() { return drawBufferIndices; }
}
