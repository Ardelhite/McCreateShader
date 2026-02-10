package com.imperialarchitects.mccreateshader.shader.pipeline;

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

    /** Which color attachments this pass writes to (bitmask). */
    private int drawBuffersMask = 1; // Default: only colortex0

    /** Full-screen quad VAO for rendering. */
    private static int quadVao = 0;
    private static int quadVbo = 0;

    public CompositeProgram(Stage stage) {
        super(stage.getFileName());
        this.stage = stage;
    }

    /**
     * Set which color attachments this pass writes to.
     * Parsed from shader pack's shader.properties or source comments.
     */
    public void setDrawBuffersMask(int mask) {
        this.drawBuffersMask = mask;
    }

    /**
     * Render the full-screen quad for this composite pass.
     */
    public void renderFullScreenQuad() {
        if (!isCompiled()) return;

        bind();
        bindSamplerUnits();

        ensureQuadVao();
        org.lwjgl.opengl.GL30.glBindVertexArray(quadVao);
        GL11.glDrawArrays(GL11.GL_TRIANGLE_STRIP, 0, 4);
        org.lwjgl.opengl.GL30.glBindVertexArray(0);

        unbind();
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
    public int getDrawBuffersMask() { return drawBuffersMask; }
}
