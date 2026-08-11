package com.novacraftshader.integration.sodium;

import java.util.List;

/**
 * Sodium 0.6.x.
 *
 * <p>Kept alongside {@link Sodium08Adapter} rather than folded into it because
 * three of the four anchors changed shape between the two lines:
 *
 * <ul>
 *   <li>{@code ChunkRenderer.render} gained a sixth parameter</li>
 *   <li>{@code OcclusionCuller.findVisible} took a nested {@code Visitor}, which
 *       moved out to {@code lists.RenderSectionVisitor}</li>
 *   <li>{@code ChunkBuildBuffers.createMesh} went from two parameters to
 *       four</li>
 * </ul>
 *
 * <p>Only {@code StagingBuffer.enqueueCopy} is the same in both. A single
 * adapter spanning both lines would have to name every one of those
 * alternatives, and would then be unable to say which line it was actually
 * looking at -- which is the question the matrix exists to answer.
 */
final class Sodium06Adapter implements SodiumAdapter {

    private static final String PACKAGE = "net.caffeinemc.mods.sodium.client.";

    @Override
    public String name() {
        return "Sodium 0.6.x";
    }

    @Override
    public boolean supports(SodiumVersion version) {
        return version.major() == 0 && version.minor() == 6;
    }

    @Override
    public List<SodiumAnchor> anchors() {
        return List.of(
                new SodiumAnchor(SodiumIntegrationPoint.CHUNK_BUILD,
                        PACKAGE + "render.chunk.compile.ChunkBuildBuffers", "createMesh",
                        PACKAGE + "render.chunk.terrain.TerrainRenderPass", "boolean"),

                new SodiumAnchor(SodiumIntegrationPoint.BUFFER_UPLOAD,
                        PACKAGE + "gl.arena.staging.StagingBuffer", "enqueueCopy",
                        PACKAGE + "gl.device.CommandList", "java.nio.ByteBuffer",
                        PACKAGE + "gl.buffer.GlBuffer", "long"),

                new SodiumAnchor(SodiumIntegrationPoint.VISIBILITY,
                        PACKAGE + "render.chunk.occlusion.OcclusionCuller", "findVisible",
                        PACKAGE + "render.chunk.occlusion.OcclusionCuller$Visitor",
                        PACKAGE + "render.viewport.Viewport", "float", "boolean", "int"),

                new SodiumAnchor(SodiumIntegrationPoint.DRAW_SUBMISSION,
                        PACKAGE + "render.chunk.ChunkRenderer", "render",
                        PACKAGE + "render.chunk.ChunkRenderMatrices",
                        PACKAGE + "gl.device.CommandList",
                        PACKAGE + "render.chunk.lists.ChunkRenderListIterable",
                        PACKAGE + "render.chunk.terrain.TerrainRenderPass",
                        PACKAGE + "render.viewport.CameraTransform"));
    }
}
