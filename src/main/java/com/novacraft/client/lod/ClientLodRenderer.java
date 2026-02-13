package com.novacraft.client.lod;

import com.mojang.blaze3d.systems.RenderSystem;
import com.novacraft.core.lod.LodChunkData;
import com.mojang.logging.LogUtils;
import org.lwjgl.opengl.*;
import org.slf4j.Logger;

import java.nio.ByteBuffer;
import java.util.Collection;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Renders LOD chunks beyond the vanilla render distance.
 * Uses a simple shader with vertex color and fog for Distant Horizons-like visuals.
 *
 * Rendering approach:
 * - Each LOD chunk generates a simple mesh (top face + side faces)
 * - Vertices have position + color + normal (28 bytes each)
 * - Basic fog blends LOD chunks into the horizon
 * - Depth writes ensure LOD doesn't overlap vanilla chunks
 */
public final class ClientLodRenderer {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** LOD vertex format: position(3f) + color(1i) + normal(3f) = 28 bytes */
    private static final int LOD_VERTEX_STRIDE = 28;

    /** Shader program for LOD rendering. */
    private int programId;
    private int vertexShaderId;
    private int fragmentShaderId;

    // Uniform locations
    private int uModelViewProj = -1;
    private int uFogColor = -1;
    private int uFogStart = -1;
    private int uFogEnd = -1;

    /** Shared VAO for LOD rendering. */
    private int vao;
    private int vbo;
    private int currentVboCapacity;

    private boolean initialized = false;

    // Statistics
    private final AtomicInteger chunksRendered = new AtomicInteger(0);
    private final AtomicInteger quadsRendered = new AtomicInteger(0);

    /**
     * Initialize the LOD renderer. Must be called on the render thread.
     */
    public void initialize() {
        if (initialized) return;

        // Compile LOD shader
        try {
            vertexShaderId = compileShader(GL20.GL_VERTEX_SHADER, LOD_VERTEX_SHADER);
            fragmentShaderId = compileShader(GL20.GL_FRAGMENT_SHADER, LOD_FRAGMENT_SHADER);

            programId = GL20.glCreateProgram();
            GL20.glAttachShader(programId, vertexShaderId);
            GL20.glAttachShader(programId, fragmentShaderId);

            GL20.glBindAttribLocation(programId, 0, "in_Position");
            GL20.glBindAttribLocation(programId, 1, "in_Color");
            GL20.glBindAttribLocation(programId, 2, "in_Normal");

            GL20.glLinkProgram(programId);
            if (GL20.glGetProgrami(programId, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
                String log = GL20.glGetProgramInfoLog(programId);
                LOGGER.error("LOD shader link failed: {}", log);
                return;
            }

            uModelViewProj = GL20.glGetUniformLocation(programId, "u_ModelViewProj");
            uFogColor = GL20.glGetUniformLocation(programId, "u_FogColor");
            uFogStart = GL20.glGetUniformLocation(programId, "u_FogStart");
            uFogEnd = GL20.glGetUniformLocation(programId, "u_FogEnd");

        } catch (RuntimeException e) {
            LOGGER.error("Failed to compile LOD shader", e);
            return;
        }

        // Create VAO/VBO
        vao = GL30.glGenVertexArrays();
        vbo = GL15.glGenBuffers();
        currentVboCapacity = 0;

        GL30.glBindVertexArray(vao);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vbo);

        // Position (3 float)
        GL20.glVertexAttribPointer(0, 3, GL11.GL_FLOAT, false, LOD_VERTEX_STRIDE, 0);
        GL20.glEnableVertexAttribArray(0);
        // Color (4 ubyte, normalized, packed as int)
        GL20.glVertexAttribPointer(1, 4, GL11.GL_UNSIGNED_BYTE, true, LOD_VERTEX_STRIDE, 12);
        GL20.glEnableVertexAttribArray(1);
        // Normal (3 float)
        GL20.glVertexAttribPointer(2, 3, GL11.GL_FLOAT, false, LOD_VERTEX_STRIDE, 16);
        GL20.glEnableVertexAttribArray(2);

        GL30.glBindVertexArray(0);

        initialized = true;
        LOGGER.info("LOD renderer initialized");
    }

    /**
     * Render all visible LOD chunks.
     *
     * @param chunks collection of LOD chunk data to render
     * @param mvpMatrix model-view-projection matrix (16 floats)
     * @param fogColor fog color (r, g, b, a)
     * @param fogStart fog start distance
     * @param fogEnd fog end distance
     * @param camY camera Y position
     */
    public void render(Collection<LodChunkData> chunks, float[] mvpMatrix,
                       float[] fogColor, float fogStart, float fogEnd, float camY) {
        if (!initialized || chunks.isEmpty()) return;

        chunksRendered.set(0);
        quadsRendered.set(0);

        // Save GL state
        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(true);
        RenderSystem.disableBlend();
        RenderSystem.enableCull();

        GL20.glUseProgram(programId);

        if (uModelViewProj >= 0) GL20.glUniformMatrix4fv(uModelViewProj, false, mvpMatrix);
        if (uFogColor >= 0) GL20.glUniform4fv(uFogColor, fogColor);
        if (uFogStart >= 0) GL20.glUniform1f(uFogStart, fogStart);
        if (uFogEnd >= 0) GL20.glUniform1f(uFogEnd, fogEnd);

        GL30.glBindVertexArray(vao);

        for (LodChunkData chunk : chunks) {
            ByteBuffer mesh = LodMeshGenerator.generateMesh(chunk, camY);
            if (mesh == null || mesh.remaining() == 0) continue;

            uploadAndDraw(mesh);
            chunksRendered.incrementAndGet();
            quadsRendered.addAndGet(mesh.remaining() / (LOD_VERTEX_STRIDE * 4));
        }

        GL30.glBindVertexArray(0);
        GL20.glUseProgram(0);
    }

    private void uploadAndDraw(ByteBuffer vertexData) {
        int dataSize = vertexData.remaining();
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vbo);

        if (dataSize > currentVboCapacity) {
            GL15.glBufferData(GL15.GL_ARRAY_BUFFER, dataSize * 2L, GL15.GL_STREAM_DRAW);
            currentVboCapacity = dataSize * 2;
        }

        GL15.glBufferSubData(GL15.GL_ARRAY_BUFFER, 0, vertexData);

        int vertexCount = dataSize / LOD_VERTEX_STRIDE;
        GL11.glDrawArrays(GL11.GL_QUADS, 0, vertexCount);
    }

    /**
     * Dispose GL resources.
     */
    public void dispose() {
        if (!initialized) return;

        if (vbo != 0) { GL15.glDeleteBuffers(vbo); vbo = 0; }
        if (vao != 0) { GL30.glDeleteVertexArrays(vao); vao = 0; }
        if (vertexShaderId != 0) { GL20.glDeleteShader(vertexShaderId); vertexShaderId = 0; }
        if (fragmentShaderId != 0) { GL20.glDeleteShader(fragmentShaderId); fragmentShaderId = 0; }
        if (programId != 0) { GL20.glDeleteProgram(programId); programId = 0; }

        initialized = false;
    }

    private static int compileShader(int type, String source) {
        int shader = GL20.glCreateShader(type);
        GL20.glShaderSource(shader, source);
        GL20.glCompileShader(shader);
        if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            String log = GL20.glGetShaderInfoLog(shader);
            GL20.glDeleteShader(shader);
            throw new RuntimeException("LOD shader compile error: " + log);
        }
        return shader;
    }

    // Statistics
    public int getChunksRendered() { return chunksRendered.get(); }
    public int getQuadsRendered() { return quadsRendered.get(); }
    public boolean isInitialized() { return initialized; }

    // ===== GLSL 410 Core Shaders =====

    private static final String LOD_VERTEX_SHADER = """
            #version 410 core
            layout(location = 0) in vec3 in_Position;
            layout(location = 1) in vec4 in_Color;
            layout(location = 2) in vec3 in_Normal;

            uniform mat4 u_ModelViewProj;

            out vec4 v_Color;
            out vec3 v_Normal;
            out float v_Distance;

            void main() {
                gl_Position = u_ModelViewProj * vec4(in_Position, 1.0);
                v_Color = in_Color;
                v_Normal = in_Normal;
                v_Distance = length(in_Position);
            }
            """;

    private static final String LOD_FRAGMENT_SHADER = """
            #version 410 core
            in vec4 v_Color;
            in vec3 v_Normal;
            in float v_Distance;

            uniform vec4 u_FogColor;
            uniform float u_FogStart;
            uniform float u_FogEnd;

            out vec4 fragColor;

            void main() {
                // Basic directional lighting
                vec3 lightDir = normalize(vec3(0.3, 1.0, 0.5));
                float diffuse = max(dot(v_Normal, lightDir), 0.0) * 0.4 + 0.6;

                vec4 color = v_Color;
                color.rgb *= diffuse;

                // Fog
                float fogFactor = clamp((u_FogEnd - v_Distance) / (u_FogEnd - u_FogStart), 0.0, 1.0);
                color.rgb = mix(u_FogColor.rgb, color.rgb, fogFactor);

                fragColor = color;
            }
            """;
}
