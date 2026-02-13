package com.novacraft.client.shader.pipeline;

import org.lwjgl.opengl.GL20;

/**
 * Shadow map rendering program.
 * Renders the scene from the sun/moon light perspective into shadow depth textures.
 *
 * Standard shadow programs:
 *   shadow        - Main shadow pass (terrain + entities)
 *   shadow_solid  - Solid geometry only
 *   shadow_cutout - Geometry with alpha test
 *
 * After shadow rendering, optional shadowcomp passes can process the shadow map
 * (e.g., variance shadow map generation, shadow filtering).
 *
 * Shadow matrices:
 *   shadowModelView  - View matrix from light perspective
 *   shadowProjection - Orthographic projection covering the shadow area
 */
public final class ShadowProgram extends ShaderPass {

    /** Shadow-specific uniform locations. */
    private int uShadowLightPosition = -1;
    private int uShadowMapResolution = -1;
    private int uShadowDistance = -1;

    /** Shadow rendering configuration. */
    private float shadowDistance = 128.0f;
    private float shadowDistanceRenderMul = 1.0f;
    private boolean shadowHardwareFiltering = true;
    private int shadowMapResolution;

    public ShadowProgram(int shadowMapResolution) {
        super("shadow");
        this.shadowMapResolution = shadowMapResolution;
    }

    /**
     * Override attribute binding to match MC's BLOCK vertex format.
     * Shadow pass renders terrain, which uses DefaultVertexFormat.BLOCK:
     * Position=0, Color=1, UV0=2, UV2(lightmap)=3, Normal=4
     */
    @Override
    protected void bindVertexAttributes(int programId) {
        GL20.glBindAttribLocation(programId, 0, "mccs_Vertex");
        GL20.glBindAttribLocation(programId, 1, "mccs_Color");
        GL20.glBindAttribLocation(programId, 2, "mccs_MultiTexCoord0");
        GL20.glBindAttribLocation(programId, 3, "mccs_MultiTexCoord1");
        GL20.glBindAttribLocation(programId, 4, "mccs_Normal");

        // Standard Iris/OptiFine attribute names
        GL20.glBindAttribLocation(programId, 11, "mc_Entity");
        GL20.glBindAttribLocation(programId, 12, "mc_midTexCoord");
        GL20.glBindAttribLocation(programId, 13, "at_tangent");
    }

    @Override
    public boolean compile(String vertexSource, String fragmentSource) {
        boolean success = super.compile(vertexSource, fragmentSource);
        if (success) {
            uShadowLightPosition = GL20.glGetUniformLocation(getProgramId(), "shadowLightPosition");
            uShadowMapResolution = GL20.glGetUniformLocation(getProgramId(), "shadowMapResolution");
            uShadowDistance = GL20.glGetUniformLocation(getProgramId(), "shadowDistance");
        }
        return success;
    }

    /**
     * Set shadow-specific uniforms.
     */
    public void setShadowUniforms(float lightX, float lightY, float lightZ) {
        if (uShadowLightPosition >= 0) GL20.glUniform3f(uShadowLightPosition, lightX, lightY, lightZ);
        if (uShadowMapResolution >= 0) GL20.glUniform1i(uShadowMapResolution, shadowMapResolution);
        if (uShadowDistance >= 0) GL20.glUniform1f(uShadowDistance, shadowDistance);
    }

    /**
     * Set shadow matrices.
     */
    public void setShadowMatrices(float[] shadowModelView, float[] shadowProjection) {
        if (uShadowModelView >= 0) GL20.glUniformMatrix4fv(uShadowModelView, false, shadowModelView);
        if (uShadowProjection >= 0) GL20.glUniformMatrix4fv(uShadowProjection, false, shadowProjection);
    }

    // Configuration
    public float getShadowDistance() { return shadowDistance; }
    public void setShadowDistance(float distance) { this.shadowDistance = distance; }
    public float getShadowDistanceRenderMul() { return shadowDistanceRenderMul; }
    public void setShadowDistanceRenderMul(float mul) { this.shadowDistanceRenderMul = mul; }
    public boolean isShadowHardwareFiltering() { return shadowHardwareFiltering; }
    public void setShadowHardwareFiltering(boolean enabled) { this.shadowHardwareFiltering = enabled; }
    public int getShadowMapResolution() { return shadowMapResolution; }
}
