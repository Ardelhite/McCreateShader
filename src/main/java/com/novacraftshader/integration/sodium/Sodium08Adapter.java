package com.novacraftshader.integration.sodium;

import java.util.List;

/**
 * Sodium 0.7.x and 0.8.x.
 *
 * <p>The two lines are claimed together because the anchors below hold for
 * both. That is a claim the anchor check tests on every launch rather than an
 * assumption: a 0.7 that turns out to differ reports as degraded, naming the
 * member that moved, instead of being patched wrongly.
 *
 * <p>See {@link Sodium06Adapter} for what changed on the way here.
 */
final class Sodium08Adapter implements SodiumAdapter {

    private static final String PACKAGE = "net.caffeinemc.mods.sodium.client.";

    @Override
    public String name() {
        return "Sodium 0.7.x - 0.8.x";
    }

    @Override
    public boolean supports(SodiumVersion version) {
        return version.major() == 0 && (version.minor() == 7 || version.minor() == 8);
    }

    @Override
    public List<SodiumAnchor> anchors() {
        return List.of(
                new SodiumAnchor(SodiumIntegrationPoint.CHUNK_BUILD,
                        PACKAGE + "render.chunk.compile.ChunkBuildBuffers", "createMesh",
                        PACKAGE + "render.chunk.terrain.TerrainRenderPass",
                        "int", "boolean", "boolean"),

                new SodiumAnchor(SodiumIntegrationPoint.BUFFER_UPLOAD,
                        PACKAGE + "gl.arena.staging.StagingBuffer", "enqueueCopy",
                        PACKAGE + "gl.device.CommandList", "java.nio.ByteBuffer",
                        PACKAGE + "gl.buffer.GlBuffer", "long"),

                new SodiumAnchor(SodiumIntegrationPoint.VISIBILITY,
                        PACKAGE + "render.chunk.occlusion.OcclusionCuller", "findVisible",
                        PACKAGE + "render.chunk.lists.RenderSectionVisitor",
                        PACKAGE + "render.viewport.Viewport", "float", "boolean", "int"),

                new SodiumAnchor(SodiumIntegrationPoint.DRAW_SUBMISSION,
                        PACKAGE + "render.chunk.ChunkRenderer", "render",
                        PACKAGE + "render.chunk.ChunkRenderMatrices",
                        PACKAGE + "gl.device.CommandList",
                        PACKAGE + "render.chunk.lists.ChunkRenderListIterable",
                        PACKAGE + "render.chunk.terrain.TerrainRenderPass",
                        PACKAGE + "render.viewport.CameraTransform", "boolean"));
    }
}
