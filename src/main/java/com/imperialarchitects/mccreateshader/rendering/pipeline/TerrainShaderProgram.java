package com.imperialarchitects.mccreateshader.rendering.pipeline;

import com.imperialarchitects.mccreateshader.rendering.gl.GlStateManager41;
import com.imperialarchitects.mccreateshader.rendering.vertex.CompactVertexFormat;
import com.mojang.logging.LogUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;
import org.slf4j.Logger;

/**
 * Terrain shader program for rendering chunk geometry with the compact vertex format.
 * GLSL version 410 core (OpenGL 4.1 compatible for macOS).
 *
 * Features:
 * - Decodes compact vertex format (position from fixed-point shorts, etc.)
 * - Fog calculation (linear/exponential)
 * - Lightmap sampling
 * - Block atlas texture sampling
 * - Chunk section origin offset via uniform
 */
public final class TerrainShaderProgram {

    private static final Logger LOGGER = LogUtils.getLogger();

    private int programId = 0;
    private int vertexShaderId = 0;
    private int fragmentShaderId = 0;

    // Uniform locations
    private int uModelViewProj = -1;
    private int uSectionOrigin = -1;
    private int uBlockAtlas = -1;
    private int uLightmap = -1;
    private int uFogColor = -1;
    private int uFogStart = -1;
    private int uFogEnd = -1;
    private int uFogShape = -1;

    private boolean compiled = false;

    /**
     * Compile and link the terrain shader program.
     * Must be called on the render thread.
     *
     * @return true if compilation succeeded
     */
    public boolean compile() {
        if (compiled) return true;

        try {
            vertexShaderId = compileShader(GL20.GL_VERTEX_SHADER, VERTEX_SHADER_SOURCE);
            fragmentShaderId = compileShader(GL20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER_SOURCE);

            programId = GL20.glCreateProgram();
            GL20.glAttachShader(programId, vertexShaderId);
            GL20.glAttachShader(programId, fragmentShaderId);

            // Bind attribute locations to match CompactVertexFormat
            GL20.glBindAttribLocation(programId, CompactVertexFormat.ATTRIB_POSITION, "in_Position");
            GL20.glBindAttribLocation(programId, CompactVertexFormat.ATTRIB_COLOR, "in_Color");
            GL20.glBindAttribLocation(programId, CompactVertexFormat.ATTRIB_TEXCOORD, "in_TexCoord");
            GL20.glBindAttribLocation(programId, CompactVertexFormat.ATTRIB_LIGHTMAP, "in_LightMap");
            GL20.glBindAttribLocation(programId, CompactVertexFormat.ATTRIB_NORMAL, "in_Normal");

            GL20.glLinkProgram(programId);

            if (GL20.glGetProgrami(programId, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
                String log = GL20.glGetProgramInfoLog(programId);
                LOGGER.error("Terrain shader link failed: {}", log);
                dispose();
                return false;
            }

            // Look up uniform locations
            uModelViewProj = GL20.glGetUniformLocation(programId, "u_ModelViewProj");
            uSectionOrigin = GL20.glGetUniformLocation(programId, "u_SectionOrigin");
            uBlockAtlas = GL20.glGetUniformLocation(programId, "u_BlockAtlas");
            uLightmap = GL20.glGetUniformLocation(programId, "u_Lightmap");
            uFogColor = GL20.glGetUniformLocation(programId, "u_FogColor");
            uFogStart = GL20.glGetUniformLocation(programId, "u_FogStart");
            uFogEnd = GL20.glGetUniformLocation(programId, "u_FogEnd");
            uFogShape = GL20.glGetUniformLocation(programId, "u_FogShape");

            compiled = true;
            LOGGER.info("Terrain shader compiled successfully (program={})", programId);
            return true;

        } catch (Exception e) {
            LOGGER.error("Failed to compile terrain shader", e);
            dispose();
            return false;
        }
    }

    /**
     * Bind this shader program for rendering.
     */
    public void bind() {
        GlStateManager41.useProgram(programId);
    }

    /**
     * Unbind shader (bind program 0).
     */
    public void unbind() {
        GlStateManager41.useProgram(0);
    }

    /**
     * Set the model-view-projection matrix.
     */
    public void setModelViewProj(float[] matrix) {
        if (uModelViewProj >= 0) {
            GlStateManager41.setUniformMatrix4f(uModelViewProj, false, matrix);
        }
    }

    /**
     * Set the section origin offset (world-space position of the section).
     */
    public void setSectionOrigin(float x, float y, float z) {
        if (uSectionOrigin >= 0) {
            GL20.glUniform3f(uSectionOrigin, x, y, z);
        }
    }

    /**
     * Set the block atlas texture unit.
     */
    public void setBlockAtlasUnit(int unit) {
        if (uBlockAtlas >= 0) {
            GlStateManager41.setUniform1i(uBlockAtlas, unit);
        }
    }

    /**
     * Set the lightmap texture unit.
     */
    public void setLightmapUnit(int unit) {
        if (uLightmap >= 0) {
            GlStateManager41.setUniform1i(uLightmap, unit);
        }
    }

    /**
     * Set fog parameters.
     */
    public void setFog(float r, float g, float b, float a, float start, float end, int shape) {
        if (uFogColor >= 0) GL20.glUniform4f(uFogColor, r, g, b, a);
        if (uFogStart >= 0) GL20.glUniform1f(uFogStart, start);
        if (uFogEnd >= 0) GL20.glUniform1f(uFogEnd, end);
        if (uFogShape >= 0) GlStateManager41.setUniform1i(uFogShape, shape);
    }

    /**
     * Dispose GL resources.
     */
    public void dispose() {
        if (vertexShaderId != 0) {
            GL20.glDeleteShader(vertexShaderId);
            vertexShaderId = 0;
        }
        if (fragmentShaderId != 0) {
            GL20.glDeleteShader(fragmentShaderId);
            fragmentShaderId = 0;
        }
        if (programId != 0) {
            GL20.glDeleteProgram(programId);
            programId = 0;
        }
        compiled = false;
    }

    public boolean isCompiled() { return compiled; }
    public int getProgramId() { return programId; }

    private static int compileShader(int type, String source) {
        int shader = GL20.glCreateShader(type);
        GL20.glShaderSource(shader, source);
        GL20.glCompileShader(shader);

        if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            String log = GL20.glGetShaderInfoLog(shader);
            GL20.glDeleteShader(shader);
            throw new RuntimeException("Shader compile error: " + log);
        }
        return shader;
    }

    // ========== GLSL 410 Core Shaders ==========

    private static final String VERTEX_SHADER_SOURCE = """
            #version 410 core

            // Compact vertex format inputs
            layout(location = 0) in vec3 in_Position;   // short x3, fixed-point 1/4096
            layout(location = 1) in vec4 in_Color;       // ubyte x4, normalized
            layout(location = 2) in vec2 in_TexCoord;    // ushort x2, normalized
            layout(location = 3) in ivec2 in_LightMap;   // ubyte x2, integer
            layout(location = 4) in vec4 in_Normal;      // 10-10-10-2 packed, normalized

            uniform mat4 u_ModelViewProj;
            uniform vec3 u_SectionOrigin;

            out vec4 v_Color;
            out vec2 v_TexCoord;
            out vec2 v_LightCoord;
            out vec3 v_Normal;
            out float v_FogDistance;

            const float POSITION_SCALE = 1.0 / 4096.0;
            const float LIGHT_SCALE = 1.0 / 15.0;

            void main() {
                // Decode position from fixed-point shorts
                vec3 localPos = in_Position * POSITION_SCALE;
                vec3 worldPos = localPos + u_SectionOrigin;

                gl_Position = u_ModelViewProj * vec4(worldPos, 1.0);

                v_Color = in_Color;
                v_TexCoord = in_TexCoord;

                // Convert light levels (0-15) to lightmap texture coordinates
                // Lightmap texture expects coords in [0.5/16, 15.5/16] range
                v_LightCoord = (vec2(in_LightMap) + 0.5) / 16.0;

                v_Normal = in_Normal.xyz;
                v_FogDistance = length(worldPos);
            }
            """;

    private static final String FRAGMENT_SHADER_SOURCE = """
            #version 410 core

            in vec4 v_Color;
            in vec2 v_TexCoord;
            in vec2 v_LightCoord;
            in vec3 v_Normal;
            in float v_FogDistance;

            uniform sampler2D u_BlockAtlas;
            uniform sampler2D u_Lightmap;
            uniform vec4 u_FogColor;
            uniform float u_FogStart;
            uniform float u_FogEnd;
            uniform int u_FogShape; // 0 = sphere, 1 = cylinder

            out vec4 fragColor;

            void main() {
                // Sample block texture
                vec4 texColor = texture(u_BlockAtlas, v_TexCoord);

                // Alpha test (cutout)
                if (texColor.a < 0.1) discard;

                // Apply vertex color (biome tint + ambient occlusion)
                vec4 color = texColor * v_Color;

                // Apply lightmap
                vec3 light = texture(u_Lightmap, v_LightCoord).rgb;
                color.rgb *= light;

                // Apply fog
                float fogFactor = clamp((u_FogEnd - v_FogDistance) / (u_FogEnd - u_FogStart), 0.0, 1.0);
                color.rgb = mix(u_FogColor.rgb, color.rgb, fogFactor);

                fragColor = color;
            }
            """;
}
