package com.novacraftshader.integration;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.novacraftshader.core.CommandPool;
import com.novacraftshader.core.DeviceMemory;
import com.novacraftshader.core.GpuBuffer;
import com.novacraftshader.core.GpuImage;
import com.novacraftshader.core.LogicalDevice;
import com.novacraftshader.core.VulkanContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.core.BlockPos;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Mirrors Minecraft's terrain data into Vulkan as the game produces it.
 *
 * <p>The game keeps building chunk meshes exactly as before -- on its worker
 * threads, uploaded to GL on the render thread. This class taps two existing
 * moments rather than adding any new machinery:
 *
 * <ul>
 *   <li><b>Mesh upload.</b> When a {@code VertexBuffer} receives a mesh in the
 *       BLOCK format, the same bytes also go into a Vulkan buffer, keyed by
 *       the {@code VertexBuffer}'s identity. The vertex layout is consumed
 *       byte for byte ({@code TerrainPipeline#VERTEX_STRIDE}), so this is one
 *       memcpy into shared memory -- on Apple's unified memory that is also
 *       where the GPU wants it (plan section 8).</li>
 *   <li><b>The solid pass.</b> When {@code renderSectionLayer} runs for
 *       {@code RenderType.solid}, the camera, both matrices and the visible
 *       sections are recorded. The visible list is vanilla's own
 *       frustum-culled list, so CPU culling comes for free and stays the
 *       correctness reference the plan asks for.</li>
 * </ul>
 *
 * <p>The presenter consumes the recorded pass at flip time on the same thread;
 * everything here is render-thread only and needs no locks. A mesh whose
 * {@code VertexBuffer} closes is not freed immediately -- frames in flight may
 * still read it -- but parked and released a fixed number of frames later.
 *
 * <p>The block atlas crosses over once by GL readback: the shadow context is
 * current on this thread, so {@code glGetTexImage} can lift the exact texture
 * the game plays with, and the mirror uploads it to a sampled Vulkan image.
 * Resource reloads that rebuild the atlas are not tracked yet.
 */
public final class TerrainMirror {

    private static final Logger LOGGER = LoggerFactory.getLogger(TerrainMirror.class);

    /** Frames a retired buffer is kept alive for frames still in flight. */
    private static final int RETIRE_FRAMES = 8;

    /** One mirrored mesh: the vertex bytes on the GPU and how much to draw. */
    record Mesh(GpuBuffer vertices, int vertexCount, int indexCount) {}

    /** One section of the recorded pass: where it sits and whose mesh it is. */
    record SectionDraw(float offsetX, float offsetY, float offsetZ, VertexBuffer key) {}

    /** One recorded terrain pass of the current frame. */
    record Pass(String name, boolean translucent, Matrix4f view, Matrix4f projection,
                float[] fogColor, float fogStart, float fogEnd, float fogShape,
                List<SectionDraw> sections) {}

    /**
     * The terrain passes, in the order vanilla draws them. All four share the
     * BLOCK vertex format; the cutout pair relies on the shader's alpha
     * discard where vanilla uses alpha testing, and translucent switches to a
     * blending pipeline with its sections recorded back to front, mirroring
     * vanilla's reversed iteration. Within-mesh sorting is vanilla's own
     * resort, inherited with the mesh bytes.
     */
    private static final String[] PASS_ORDER = {"solid", "cutout_mipped", "cutout",
            "translucent"};

    private record Retired(GpuBuffer buffer, int framesLeft) {}

    private static VulkanContext context;
    private static DeviceMemory allocator;
    private static CommandPool commands;

    // ---- Metal backend state (B3): mesh bytes in shared MTLBuffers, keyed
    // the same way. The presenter reads {buffer, vertexCount, indexCount}.
    private static boolean metalMode;
    private static final Map<VertexBuffer, long[]> metalMeshes = new IdentityHashMap<>();
    /** Retired {handle, framesLeft}, released through MetalBridge. */
    private static final ArrayDeque<long[]> metalRetired = new ArrayDeque<>();

    private static final Map<VertexBuffer, Mesh> meshes = new IdentityHashMap<>();
    private static final ArrayDeque<Retired> retired = new ArrayDeque<>();
    private static final Map<String, Pass> currentPasses = new java.util.HashMap<>();

    private static GpuBuffer quadIndices;
    private static int quadIndexCapacity;

    private static GpuImage atlas;
    private static boolean atlasFailed;
    private static int lightmapGlId;
    private static GpuImage lightmap;
    private static GpuBuffer lightmapStaging;
    private static ByteBuffer lightmapScratch;
    private static int atlasGlId;
    private static GpuBuffer atlasStaging;
    private static ByteBuffer atlasScratch;
    private static long frames;

    private static long meshBytesMirrored;
    private static long meshesMirrored;

    private TerrainMirror() {}

    /** Give the mirror a device to upload into. Render thread. */
    public static void install(VulkanContext vulkanContext) {
        context = vulkanContext;
        LogicalDevice device = vulkanContext.computeDevice();
        if (device != null && device.isUsable()) {
            allocator = new DeviceMemory(device);
            commands = CommandPool.create(device);
        }
    }

    /** Mirror into shared MTLBuffers instead of Vulkan memory. Render thread. */
    public static void installMetal() {
        metalMode = true;
    }

    public static boolean isMetalMode() {
        return metalMode;
    }

    /** Release everything. Call after the presenter's device wait. */
    public static void uninstall() {
        currentPasses.clear();
        for (long[] mesh : metalMeshes.values()) {
            com.novacraftshader.metal.MetalBridge.release(mesh[0]);
        }
        metalMeshes.clear();
        while (!metalRetired.isEmpty()) {
            com.novacraftshader.metal.MetalBridge.release(metalRetired.pollFirst()[0]);
        }
        metalMode = false;
        for (Mesh mesh : meshes.values()) {
            mesh.vertices().close();
        }
        meshes.clear();
        while (!retired.isEmpty()) {
            retired.pollFirst().buffer().close();
        }
        if (quadIndices != null) {
            quadIndices.close();
            quadIndices = null;
            quadIndexCapacity = 0;
        }
        if (atlas != null) {
            atlas.close();
            atlas = null;
        }
        if (atlasStaging != null) {
            atlasStaging.close();
            atlasStaging = null;
        }
        if (lightmap != null) {
            lightmap.close();
            lightmap = null;
        }
        if (lightmapStaging != null) {
            lightmapStaging.close();
            lightmapStaging = null;
        }
        if (lightmapScratch != null) {
            MemoryUtil.memFree(lightmapScratch);
            lightmapScratch = null;
        }
        if (atlasScratch != null) {
            MemoryUtil.memFree(atlasScratch);
            atlasScratch = null;
        }
        if (commands != null) {
            commands.close();
            commands = null;
        }
        if (allocator != null) {
            allocator.close();
            allocator = null;
        }
        context = null;
    }

    public static boolean isInstalled() {
        return allocator != null || metalMode;
    }

    // ---- called from the mixins ----

    /** A mesh is being uploaded to GL; mirror it if it is terrain. */
    public static void captureMesh(VertexBuffer key, MeshData mesh) {
        long timing = MirrorTiming.begin();
        try {
            captureMeshInner(key, mesh);
        } finally {
            MirrorTiming.end("terrain.captureMesh", timing);
        }
    }

    private static void captureMeshInner(VertexBuffer key, MeshData mesh) {
        if (allocator == null && !metalMode) {
            return;
        }
        MeshData.DrawState state = mesh.drawState();
        if (state.format() != DefaultVertexFormat.BLOCK
                || state.mode() != VertexFormat.Mode.QUADS) {
            return;
        }

        evict(key);

        ByteBuffer bytes = mesh.vertexBuffer();
        int byteCount = bytes.remaining();
        if (metalMode) {
            long buffer = com.novacraftshader.metal.MetalBridge
                    .createSharedBuffer(byteCount);
            if (buffer == 0) {
                return;
            }
            MemoryUtil.memCopy(MemoryUtil.memAddress(bytes),
                    com.novacraftshader.metal.MetalBridge.bufferContents(buffer),
                    byteCount);
            int metalVertexCount = state.vertexCount();
            metalMeshes.put(key, new long[]{buffer, metalVertexCount,
                    metalVertexCount / 4 * 6,
                    com.novacraftshader.metal.MetalBridge.bufferGpuAddress(buffer)});
            meshesMirrored++;
            meshBytesMirrored += byteCount;
            SodiumTerrainMirror.ensureMetalQuadCapacity(metalVertexCount / 4);
            return;
        }
        LogicalDevice device = context.computeDevice();
        GpuBuffer buffer = GpuBuffer.create(device, allocator, byteCount,
                VK10.VK_BUFFER_USAGE_VERTEX_BUFFER_BIT, DeviceMemory.Use.HOST_UPLOAD);
        if (buffer == null) {
            return;
        }
        // duplicate() so the game's own upload still sees its positions.
        if (buffer.write(bytes.duplicate()) != null) {
            buffer.close();
            return;
        }

        int vertexCount = state.vertexCount();
        meshes.put(key, new Mesh(buffer, vertexCount, vertexCount / 4 * 6));
        meshesMirrored++;
        meshBytesMirrored += byteCount;
        ensureQuadIndices(device, vertexCount / 4);
    }

    /** The GL buffer is closing; park the mirror copy until frames drain. */
    public static void evict(VertexBuffer key) {
        Mesh mesh = meshes.remove(key);
        if (mesh != null) {
            retired.addLast(new Retired(mesh.vertices(), RETIRE_FRAMES));
        }
        long[] metalMesh = metalMeshes.remove(key);
        if (metalMesh != null) {
            metalRetired.addLast(new long[]{metalMesh[0], RETIRE_FRAMES});
        }
    }

    /** A terrain pass is being drawn; record it if it is one of ours. */
    public static void captureSolidPass(RenderType type, double cameraX, double cameraY,
                                        double cameraZ, Matrix4f view, Matrix4f projection,
                                        Iterable<SectionRenderDispatcher.RenderSection> visible) {
        long timing = MirrorTiming.begin();
        try {
            captureSolidPassInner(type, cameraX, cameraY, cameraZ, view,
                    projection, visible);
        } finally {
            MirrorTiming.end("terrain.capturePass", timing);
        }
    }

    private static void captureSolidPassInner(RenderType type, double cameraX, double cameraY,
                                        double cameraZ, Matrix4f view, Matrix4f projection,
                                        Iterable<SectionRenderDispatcher.RenderSection> visible) {
        if (allocator == null && !metalMode) {
            return;
        }
        String name = passName(type);
        if (name == null) {
            return;
        }
        // The lightmap is bound to shader texture unit 2 for every terrain
        // pass (vanilla and Sodium alike); this is the one reliable moment to
        // learn its GL name.
        int boundLightmap = RenderSystem.getShaderTexture(2);
        if (boundLightmap != 0) {
            lightmapGlId = boundLightmap;
        }
        boolean translucent = type == RenderType.translucent();
        List<SectionDraw> sections = new ArrayList<>();
        for (SectionRenderDispatcher.RenderSection section : visible) {
            if (section.getCompiled().isEmpty(type)) {
                continue;
            }
            BlockPos origin = section.getOrigin();
            sections.add(new SectionDraw(
                    (float) (origin.getX() - cameraX),
                    (float) (origin.getY() - cameraY),
                    (float) (origin.getZ() - cameraZ),
                    section.getBuffer(type)));
        }
        if (translucent) {
            // The visible list runs front to back; vanilla walks it backwards
            // for this pass so nearer water blends over farther water.
            java.util.Collections.reverse(sections);
        }
        float[] fogColor = RenderSystem.getShaderFogColor();
        currentPasses.put(name, new Pass(name, translucent,
                new Matrix4f(view), new Matrix4f(projection),
                fogColor.clone(), RenderSystem.getShaderFogStart(),
                RenderSystem.getShaderFogEnd(),
                RenderSystem.getShaderFogShape().getIndex(), sections));
    }

    private static String passName(RenderType type) {
        if (type == RenderType.solid()) {
            return "solid";
        }
        if (type == RenderType.cutoutMipped()) {
            return "cutout_mipped";
        }
        if (type == RenderType.cutout()) {
            return "cutout";
        }
        if (type == RenderType.translucent()) {
            return "translucent";
        }
        return null;
    }

    // ---- consumed by the presenter ----

    /** The recorded passes of this frame, in vanilla's draw order. */
    public static List<Pass> passes() {
        List<Pass> ordered = new ArrayList<>(PASS_ORDER.length);
        for (String name : PASS_ORDER) {
            Pass pass = currentPasses.get(name);
            if (pass != null && !pass.sections().isEmpty()) {
                ordered.add(pass);
            }
        }
        return ordered;
    }

    /** Resolve a recorded section to its mirrored mesh, or null if gone. */
    public static Mesh mesh(VertexBuffer key) {
        return meshes.get(key);
    }

    /** Metal mirror of a section: {buffer, vertexCount, indexCount, gpuAddress}. */
    public static long[] metalMesh(VertexBuffer key) {
        return metalMeshes.get(key);
    }

    public static GpuBuffer quadIndexBuffer() {
        return quadIndices;
    }

    /** Grow the shared quad index buffer for another consumer's mesh. */
    public static void ensureQuadCapacity(int quads) {
        if (allocator != null) {
            ensureQuadIndices(context.computeDevice(), quads);
        }
    }

    /**
     * The block atlas as a sampled Vulkan image, lifted from GL on first use.
     * Requires the shadow GL context to be current, which it is at flip time.
     */
    public static GpuImage atlas() {
        if (atlas != null || atlasFailed || allocator == null) {
            return atlas;
        }
        atlas = readAtlasFromGl();
        if (atlas == null) {
            atlasFailed = true;
            LOGGER.error("The block atlas could not be mirrored; terrain will not draw.");
        }
        return atlas;
    }

    /** Age the retired buffers and refresh animated textures. Once per frame. */
    public static void endFrame() {
        // Sprite animations (water, lava, fire) are ticked into the GL atlas
        // every client tick; re-reading it at a similar cadence keeps the
        // Vulkan copy moving. 2 MB over unified memory every few frames is
        // noise next to the terrain traffic.
        frames++;
        if (atlas != null && frames % 4 == 0) {
            refreshAtlas();
        }
        // 16x16 and changing every tick (time of day, gamma, night vision):
        // refresh every frame, it costs a kilobyte. Vulkan only -- the Metal
        // presenter reads the GL name itself and owns its own upload.
        if (lightmapGlId != 0 && allocator != null) {
            refreshLightmap();
        }
        int pending = retired.size();
        for (int i = 0; i < pending; i++) {
            Retired entry = retired.pollFirst();
            if (entry.framesLeft() <= 1) {
                entry.buffer().close();
            } else {
                retired.addLast(new Retired(entry.buffer(), entry.framesLeft() - 1));
            }
        }
        int pendingMetal = metalRetired.size();
        for (int i = 0; i < pendingMetal; i++) {
            long[] entry = metalRetired.pollFirst();
            if (entry[1] <= 1) {
                com.novacraftshader.metal.MetalBridge.release(entry[0]);
            } else {
                entry[1]--;
                metalRetired.addLast(entry);
            }
        }
    }

    /** For the TestController. */
    public static Map<String, Object> report() {
        Map<String, Object> report = new java.util.LinkedHashMap<>();
        report.put("installed", isInstalled());
        report.put("meshes", meshes.size());
        report.put("meshesMirrored", meshesMirrored);
        report.put("meshBytesMirrored", meshBytesMirrored);
        report.put("retired", retired.size());
        report.put("atlas", atlas == null ? null : atlas.width() + "x" + atlas.height());
        report.put("lightmapGlId", lightmapGlId);
        report.put("lightmap", lightmap == null ? null
                : lightmap.width() + "x" + lightmap.height());
        Map<String, Object> passSections = new java.util.LinkedHashMap<>();
        for (String name : PASS_ORDER) {
            Pass pass = currentPasses.get(name);
            passSections.put(name, pass == null ? null : pass.sections().size());
        }
        report.put("passSections", passSections);
        return report;
    }

    // ---- internals ----

    /** Grow the shared quad→triangle index buffer to cover {@code quads}. */
    private static void ensureQuadIndices(LogicalDevice device, int quads) {
        if (quads <= quadIndexCapacity) {
            return;
        }
        int capacity = Math.max(quads, Math.max(4096, quadIndexCapacity * 2));
        GpuBuffer grown = GpuBuffer.create(device, allocator,
                (long) capacity * 6 * Integer.BYTES,
                VK10.VK_BUFFER_USAGE_INDEX_BUFFER_BIT, DeviceMemory.Use.HOST_UPLOAD);
        if (grown == null) {
            return;
        }
        ByteBuffer indices = MemoryUtil.memAlloc(capacity * 6 * Integer.BYTES);
        try {
            for (int quad = 0; quad < capacity; quad++) {
                int base = quad * 4;
                indices.putInt(base).putInt(base + 1).putInt(base + 2)
                        .putInt(base + 2).putInt(base + 3).putInt(base);
            }
            indices.flip();
            if (grown.write(indices) != null) {
                grown.close();
                return;
            }
        } finally {
            MemoryUtil.memFree(indices);
        }

        if (quadIndices != null) {
            // Frames in flight may still index through the old buffer.
            retired.addLast(new Retired(quadIndices, RETIRE_FRAMES));
        }
        quadIndices = grown;
        quadIndexCapacity = capacity;
    }

    private static GpuImage readAtlasFromGl() {
        int glId;
        try {
            glId = Minecraft.getInstance().getTextureManager()
                    .getTexture(TextureAtlas.LOCATION_BLOCKS).getId();
        } catch (Throwable t) {
            LOGGER.error("The block atlas texture is not available: {}", t.toString());
            return null;
        }
        atlasGlId = glId;

        int previous = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        ByteBuffer pixels = null;
        try {
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, glId);
            int width = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0,
                    GL11.GL_TEXTURE_WIDTH);
            int height = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0,
                    GL11.GL_TEXTURE_HEIGHT);
            if (width <= 0 || height <= 0) {
                LOGGER.error("The block atlas reports size {}x{}", width, height);
                return null;
            }
            pixels = MemoryUtil.memAlloc(width * height * 4);
            GL11.glGetTexImage(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA,
                    GL11.GL_UNSIGNED_BYTE, pixels);

            return uploadAtlas(pixels, width, height);
        } finally {
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, previous);
            if (pixels != null) {
                MemoryUtil.memFree(pixels);
            }
        }
    }

    /** The mirrored lightmap, or null until a terrain pass has bound one. */
    public static GpuImage lightmap() {
        return lightmap;
    }

    /** Another seam saw a plausible lightmap id on texture unit 2. */
    public static void noteLightmapCandidate(int glId) {
        if (glId != 0 && lightmapGlId == 0) {
            lightmapGlId = glId;
        }
    }

    /** The GL name of the lightmap, for backends with their own upload path. */
    public static int lightmapGlIdRaw() {
        return lightmapGlId;
    }

    /** Mirror the 16x16 lightmap the game computed this frame. */
    private static void refreshLightmap() {
        int previous = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        try {
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, lightmapGlId);
            int width = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0,
                    GL11.GL_TEXTURE_WIDTH);
            int height = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0,
                    GL11.GL_TEXTURE_HEIGHT);
            if (width <= 0 || height <= 0) {
                return;
            }
            if (lightmap == null) {
                LogicalDevice device = context.computeDevice();
                lightmap = GpuImage.create(device, allocator, width, height,
                        VK10.VK_FORMAT_R8G8B8A8_UNORM,
                        VK10.VK_IMAGE_USAGE_SAMPLED_BIT
                                | VK10.VK_IMAGE_USAGE_TRANSFER_DST_BIT);
                if (lightmap == null) {
                    lightmapGlId = 0;
                    return;
                }
                lightmapStaging = GpuBuffer.create(device, allocator,
                        (long) width * height * 4,
                        VK10.VK_BUFFER_USAGE_TRANSFER_SRC_BIT,
                        DeviceMemory.Use.HOST_UPLOAD);
                lightmapScratch = MemoryUtil.memAlloc(width * height * 4);
                LOGGER.info("Lightmap mirrored to Vulkan: {}x{}", width, height);
            }
            lightmapScratch.clear();
            GL11.glGetTexImage(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA,
                    GL11.GL_UNSIGNED_BYTE, lightmapScratch);
        } finally {
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, previous);
        }
        if (lightmapStaging == null
                || lightmapStaging.write(lightmapScratch.duplicate().clear()) != null) {
            return;
        }
        int width = lightmap.width();
        int height = lightmap.height();
        commands.submit(commandBuffer -> {
            lightmap.transition(commandBuffer,
                    VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    VK10.VK_PIPELINE_STAGE_VERTEX_SHADER_BIT,
                    VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                    VK10.VK_ACCESS_SHADER_READ_BIT, VK10.VK_ACCESS_TRANSFER_WRITE_BIT);
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkBufferImageCopy.Buffer region = VkBufferImageCopy.calloc(1, stack);
                region.get(0).bufferOffset(0).bufferRowLength(0).bufferImageHeight(0);
                region.get(0).imageSubresource()
                        .aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                        .mipLevel(0).baseArrayLayer(0).layerCount(1);
                region.get(0).imageOffset().set(0, 0, 0);
                region.get(0).imageExtent().set(width, height, 1);
                VK10.vkCmdCopyBufferToImage(commandBuffer, lightmapStaging.handle(),
                        lightmap.handle(), VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                        region);
            }
            lightmap.transition(commandBuffer,
                    VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                    VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                    VK10.VK_PIPELINE_STAGE_VERTEX_SHADER_BIT,
                    VK10.VK_ACCESS_TRANSFER_WRITE_BIT, VK10.VK_ACCESS_SHADER_READ_BIT);
        });
    }

    /** Re-read the GL atlas and copy it into the existing Vulkan image. */
    private static void refreshAtlas() {
        if (atlasStaging == null || atlasScratch == null) {
            return;
        }
        int previous = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, atlasGlId);
        atlasScratch.clear();
        GL11.glGetTexImage(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA,
                GL11.GL_UNSIGNED_BYTE, atlasScratch);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, previous);
        if (atlasStaging.write(atlasScratch.duplicate().clear()) != null) {
            return;
        }
        int width = atlas.width();
        int height = atlas.height();
        commands.submit(commandBuffer -> {
            atlas.transition(commandBuffer,
                    VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    VK10.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
                    VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                    VK10.VK_ACCESS_SHADER_READ_BIT, VK10.VK_ACCESS_TRANSFER_WRITE_BIT);
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkBufferImageCopy.Buffer region = VkBufferImageCopy.calloc(1, stack);
                region.get(0).bufferOffset(0).bufferRowLength(0).bufferImageHeight(0);
                region.get(0).imageSubresource()
                        .aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                        .mipLevel(0).baseArrayLayer(0).layerCount(1);
                region.get(0).imageOffset().set(0, 0, 0);
                region.get(0).imageExtent().set(width, height, 1);
                VK10.vkCmdCopyBufferToImage(commandBuffer, atlasStaging.handle(),
                        atlas.handle(), VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, region);
            }
            atlas.transition(commandBuffer,
                    VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                    VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                    VK10.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
                    VK10.VK_ACCESS_TRANSFER_WRITE_BIT, VK10.VK_ACCESS_SHADER_READ_BIT);
        });
    }

    private static GpuImage uploadAtlas(ByteBuffer pixels, int width, int height) {
        LogicalDevice device = context.computeDevice();
        GpuImage image = GpuImage.create(device, allocator, width, height,
                VK10.VK_FORMAT_R8G8B8A8_UNORM,
                VK10.VK_IMAGE_USAGE_SAMPLED_BIT | VK10.VK_IMAGE_USAGE_TRANSFER_DST_BIT);
        if (image == null) {
            return null;
        }
        GpuBuffer staging = GpuBuffer.create(device, allocator, (long) width * height * 4,
                VK10.VK_BUFFER_USAGE_TRANSFER_SRC_BIT, DeviceMemory.Use.HOST_UPLOAD);
        if (staging == null) {
            image.close();
            return null;
        }
        // The staging buffer and scratch stay alive: refreshAtlas reuses them
        // every few frames to keep sprite animations moving.
        atlasStaging = staging;
        atlasScratch = MemoryUtil.memAlloc(width * height * 4);
        {
            if (staging.write(pixels.duplicate().clear()) != null) {
                image.close();
                return null;
            }
            String failure = commands.submit(commandBuffer -> {
                image.transition(commandBuffer,
                        VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                        VK10.VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
                        VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                        0, VK10.VK_ACCESS_TRANSFER_WRITE_BIT);
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    VkBufferImageCopy.Buffer region = VkBufferImageCopy.calloc(1, stack);
                    region.get(0).bufferOffset(0).bufferRowLength(0).bufferImageHeight(0);
                    region.get(0).imageSubresource()
                            .aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                            .mipLevel(0).baseArrayLayer(0).layerCount(1);
                    region.get(0).imageOffset().set(0, 0, 0);
                    region.get(0).imageExtent().set(width, height, 1);
                    VK10.vkCmdCopyBufferToImage(commandBuffer, staging.handle(),
                            image.handle(), VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                            region);
                }
                image.transition(commandBuffer,
                        VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                        VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                        VK10.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
                        VK10.VK_ACCESS_TRANSFER_WRITE_BIT, VK10.VK_ACCESS_SHADER_READ_BIT);
            });
            if (failure != null) {
                LOGGER.error("Atlas upload failed: {}", failure);
                image.close();
                return null;
            }
            LOGGER.info("Block atlas mirrored to Vulkan: {}x{}", width, height);
            return image;
        }
    }
}
