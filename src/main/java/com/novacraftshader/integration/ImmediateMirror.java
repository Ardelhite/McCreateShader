package com.novacraftshader.integration;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.novacraftshader.core.EntityPipeline;
import com.novacraftshader.core.GpuBuffer;
import com.novacraftshader.core.CommandPool;
import com.novacraftshader.core.DeviceMemory;
import com.novacraftshader.core.GpuImage;
import com.novacraftshader.core.LogicalDevice;
import com.novacraftshader.core.VulkanContext;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL14;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Mirrors the game's immediate-mode meshes -- entities and block entities --
 * into Vulkan, one frame at a time.
 *
 * <p>Terrain meshes persist across frames, so {@link TerrainMirror} keys them
 * by buffer identity. Immediate meshes exist for exactly one draw: built,
 * uploaded, drawn, discarded. The mirror therefore copies each mesh's bytes
 * into a per-frame <em>arena</em> -- one growable shared-memory buffer per
 * frame slot, rotated so frames still in flight keep theirs -- and records
 * alongside it everything GL read from ambient state at that moment: both
 * RenderSystem matrices, the bound texture and the shader colour. Replaying
 * the list reproduces the draws without ever having paused the game.
 *
 * <p>Only {@code NEW_ENTITY} quads are captured, which is the format all
 * entity and block-entity geometry shares. Text, GUI, clouds and sky pass
 * through untouched -- their formats differ, and they belong to later steps.
 *
 * <p>Textures are mirrored once per GL texture id via {@code glGetTexImage}
 * (the shadow context is current on this thread), each getting a descriptor
 * set from the entity pipeline. Animated or reloaded textures are stale until
 * eviction is added.
 */
public final class ImmediateMirror {

    private static final Logger LOGGER = LoggerFactory.getLogger(ImmediateMirror.class);

    /** Arena slots. Two frames may be in flight; a third is being written. */
    private static final int ARENA_SLOTS = 3;

    private static final long INITIAL_ARENA_BYTES = 1 << 20;

    /** One recorded immediate draw. */
    record Draw(long arenaOffset, int indexCount, int textureGlId, int overlayGlId,
                EntityPipeline.Kind kind, Matrix4f modelView, Matrix4f projection,
                float red, float green, float blue, float alpha) {}

    private record MirroredTexture(GpuImage image, boolean clamp, long descriptorSet) {}

    private static VulkanContext context;
    private static DeviceMemory allocator;
    private static CommandPool commands;

    // ---- Metal backend state (B3): shared MTLBuffer arenas and MTLTexture
    // mirrors, same shapes as the Vulkan side. Entries are released through
    // MetalBridge on the render thread.
    private static boolean metalMode;
    /** Per-slot {buffer, contents, size}; grown with copy like the GpuBuffers. */
    private static final long[][] metalArenas = new long[ARENA_SLOTS][];
    /** glId -> {texture, width, height, clampFlag}. */
    private static final Map<Integer, long[]> metalTextures = new HashMap<>();
    /** Retired {handle, framesLeft}; buffers and textures age the same way. */
    private static final java.util.ArrayDeque<long[]> metalRetired =
            new java.util.ArrayDeque<>();
    private static final int METAL_RETIRE_FRAMES = 8;

    private static final GpuBuffer[] arenas = new GpuBuffer[ARENA_SLOTS];
    private static int arenaIndex;
    private static long arenaCursor;
    private static final List<Draw> draws = new ArrayList<>();

    private static final Map<Integer, MirroredTexture> textures = new HashMap<>();
    private static EntityPipeline pipelineForSets;

    private static long frames;
    private static long capturedMeshes;
    private static long skippedMeshes;
    private static long droppedForSpace;

    private ImmediateMirror() {}

    /** Render thread. Called alongside {@link TerrainMirror#install}. */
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

    /** The pipeline that owns the texture descriptor sets. Presenter calls. */
    public static void setPipeline(EntityPipeline pipeline) {
        if (pipelineForSets != pipeline) {
            // Sets from the old pipeline's pool are gone with it; the images
            // survive and re-register lazily.
            pipelineForSets = pipeline;
            textures.replaceAll((id, entry) ->
                    new MirroredTexture(entry.image(), entry.clamp(), VK10.VK_NULL_HANDLE));
        }
    }

    public static boolean isInstalled() {
        return allocator != null || metalMode;
    }

    /** Release everything. After the presenter's device wait. */
    public static void uninstall() {
        draws.clear();
        for (int i = 0; i < ARENA_SLOTS; i++) {
            if (metalArenas[i] != null) {
                com.novacraftshader.metal.MetalBridge.release(metalArenas[i][0]);
                metalArenas[i] = null;
            }
        }
        for (long[] entry : metalTextures.values()) {
            com.novacraftshader.metal.MetalBridge.release(entry[0]);
        }
        metalTextures.clear();
        while (!metalRetired.isEmpty()) {
            com.novacraftshader.metal.MetalBridge.release(metalRetired.pollFirst()[0]);
        }
        metalMode = false;
        for (int i = 0; i < ARENA_SLOTS; i++) {
            if (arenas[i] != null) {
                arenas[i].close();
                arenas[i] = null;
            }
        }
        for (MirroredTexture texture : textures.values()) {
            texture.image().close();
        }
        textures.clear();
        if (overlayImage != null) {
            overlayImage.close();
            overlayImage = null;
            overlayImageGlId = 0;
        }
        pipelineForSets = null;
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

    // ---- called from the mixin ----

    /** An immediate mesh is about to be drawn by GL; mirror it if entity-like. */
    public static void capture(MeshData mesh) {
        long timing = MirrorTiming.begin();
        try {
            captureInner(mesh);
        } finally {
            MirrorTiming.end("immediate.capture", timing);
        }
    }

    private static void captureInner(MeshData mesh) {
        // The lightmap sniff must run even when this mirror is not installed:
        // the Metal backend needs the GL name too, and entity draws are the
        // one moment unit 2 reliably holds it.
        TerrainMirror.noteLightmapCandidate(RenderSystem.getShaderTexture(2));
        if (allocator == null && !metalMode) {
            return;
        }
        MeshData.DrawState state = mesh.drawState();
        VertexFormat format = state.format();
        EntityPipeline.Kind kind;
        if (format == DefaultVertexFormat.NEW_ENTITY) {
            // Resolved to the blended variant below once GL state is read.
            kind = EntityPipeline.Kind.ENTITY;
        } else if (format == DefaultVertexFormat.PARTICLE) {
            kind = EntityPipeline.Kind.PARTICLE;
        } else if (format == DefaultVertexFormat.POSITION_COLOR_TEX_LIGHTMAP) {
            kind = EntityPipeline.Kind.TEXT;
        } else if (format == DefaultVertexFormat.POSITION_TEX_COLOR) {
            kind = EntityPipeline.Kind.GUI_TEX;
        } else if (format == DefaultVertexFormat.POSITION_COLOR) {
            kind = EntityPipeline.Kind.GUI_COLOR;
        } else if (format == DefaultVertexFormat.POSITION_TEX) {
            kind = EntityPipeline.Kind.GUI_BLIT;
        } else {
            skippedMeshes++;
            return;
        }
        if (state.mode() != VertexFormat.Mode.QUADS) {
            skippedMeshes++;
            return;
        }

        float[] color = RenderSystem.getShaderColor();
        // The GL blend toggle at this instant is the render type's word on
        // translucency: entity shadows and ghostly mobs draw with it on.
        boolean blendOn = GL11.glIsEnabled(GL11.GL_BLEND);
        if (blendOn) {
            int srcRgb = GL11.glGetInteger(GL14.GL_BLEND_SRC_RGB);
            int dstRgb = GL11.glGetInteger(GL14.GL_BLEND_DST_RGB);
            boolean standard = srcRgb == GL11.GL_SRC_ALPHA
                    && dstRgb == GL11.GL_ONE_MINUS_SRC_ALPHA;
            if (!standard) {
                // Two non-standard equations have dedicated pipelines, and
                // only for the blit format that uses them.
                if (kind == EntityPipeline.Kind.GUI_BLIT
                        && srcRgb == GL11.GL_ZERO
                        && dstRgb == GL11.GL_ONE_MINUS_SRC_COLOR) {
                    kind = EntityPipeline.Kind.GUI_BLIT_MULTIPLY;
                } else if (kind == EntityPipeline.Kind.GUI_BLIT
                        && srcRgb == GL11.GL_ONE_MINUS_DST_COLOR
                        && dstRgb == GL11.GL_ONE_MINUS_SRC_COLOR) {
                    kind = EntityPipeline.Kind.GUI_BLIT_INVERT;
                } else {
                    skippedMeshes++;
                    return;
                }
            }
        }
        if (kind == EntityPipeline.Kind.ENTITY && blendOn) {
            kind = EntityPipeline.Kind.ENTITY_TRANSLUCENT;
        }
        Matrix4f projection = RenderSystem.getProjectionMatrix();
        if (kind == EntityPipeline.Kind.TEXT && projection.m33() == 0f) {
            // A perspective projection means the text sits in the world --
            // nameplates, signs -- and must depth-test against terrain.
            kind = EntityPipeline.Kind.TEXT_WORLD;
        }
        // The overlay (hurt flash) rides on texture unit 1 for entity draws.
        int overlayGlId = kind == EntityPipeline.Kind.ENTITY
                || kind == EntityPipeline.Kind.ENTITY_TRANSLUCENT
                ? RenderSystem.getShaderTexture(1) : 0;

        // Kind fully resolved; now the bytes go to whichever backend's arena.
        ByteBuffer bytes = mesh.vertexBuffer();
        int byteCount = bytes.remaining();
        long offset = arenaCursor;
        if (metalMode) {
            long[] arena = metalArenaFor(byteCount);
            if (arena == null) {
                droppedForSpace++;
                return;
            }
            MemoryUtil.memCopy(MemoryUtil.memAddress(bytes), arena[1] + offset,
                    byteCount);
        } else {
            GpuBuffer arena = arenaFor(byteCount);
            if (arena == null || arena.write(bytes.duplicate(), offset) != null) {
                droppedForSpace++;
                return;
            }
        }
        arenaCursor = offset + byteCount;

        int vertexCount = state.vertexCount();
        if (metalMode) {
            SodiumTerrainMirror.ensureMetalQuadCapacity(vertexCount / 4);
        } else {
            TerrainMirror.ensureQuadCapacity(vertexCount / 4);
        }
        draws.add(new Draw(offset, vertexCount / 4 * 6,
                RenderSystem.getShaderTexture(0), overlayGlId, kind,
                new Matrix4f(RenderSystem.getModelViewMatrix()),
                new Matrix4f(projection),
                color[0], color[1], color[2], color[3]));
        capturedMeshes++;
    }

    // ---- consumed by the presenter ----

    public static List<Draw> draws() {
        return draws;
    }

    public static GpuBuffer arena() {
        return arenas[arenaIndex];
    }

    /** The current Metal arena slot as {buffer, contents, size}, or null. */
    public static long[] metalArena() {
        return metalArenas[arenaIndex];
    }

    /**
     * The Metal mirror of a GL texture as {texture, width, height, clamp},
     * mirroring it on first sight. Null when the texture cannot be read.
     */
    public static long[] metalTexture(int glId) {
        long timing = MirrorTiming.begin();
        try {
            return metalTextureInner(glId);
        } finally {
            MirrorTiming.end("immediate.metalTexture", timing);
        }
    }

    private static long[] metalTextureInner(int glId) {
        long[] existing = metalTextures.get(glId);
        if (existing != null) {
            return existing;
        }
        int previous = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        ByteBuffer pixels = null;
        try {
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, glId);
            int wrap = GL11.glGetTexParameteri(GL11.GL_TEXTURE_2D,
                    GL11.GL_TEXTURE_WRAP_S);
            int width = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0,
                    GL11.GL_TEXTURE_WIDTH);
            int height = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0,
                    GL11.GL_TEXTURE_HEIGHT);
            if (width <= 0 || height <= 0) {
                return null;
            }
            long texture = com.novacraftshader.metal.MetalBridge
                    .createRgbaTexture(width, height);
            if (texture == 0) {
                return null;
            }
            pixels = MemoryUtil.memAlloc(width * height * 4);
            GL11.glGetTexImage(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA,
                    GL11.GL_UNSIGNED_BYTE, pixels);
            com.novacraftshader.metal.MetalBridge.textureUpload(texture,
                    width, height, MemoryUtil.memAddress(pixels));
            long[] entry = {texture, width, height,
                    wrap != GL11.GL_REPEAT ? 1 : 0};
            metalTextures.put(glId, entry);
            return entry;
        } finally {
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, previous);
            if (pixels != null) {
                MemoryUtil.memFree(pixels);
            }
        }
    }

    /**
     * The descriptor set for a draw's texture, mirroring it on first sight.
     *
     * @return the set, or VK_NULL_HANDLE when the texture cannot be mirrored
     */
    public static long textureSet(int glId) {
        if (pipelineForSets == null) {
            return VK10.VK_NULL_HANDLE;
        }
        MirroredTexture existing = textures.get(glId);
        if (existing != null && existing.descriptorSet() != VK10.VK_NULL_HANDLE) {
            return existing.descriptorSet();
        }
        boolean clamp;
        GpuImage image;
        if (existing != null) {
            image = existing.image();
            clamp = existing.clamp();
        } else {
            image = readTextureFromGl(glId);
            if (image == null) {
                return VK10.VK_NULL_HANDLE;
            }
            clamp = lastReadWasClamped;
        }
        long set = pipelineForSets.registerTexture(image, clamp);
        textures.put(glId, new MirroredTexture(image, clamp, set));
        return set;
    }

    private static GpuImage overlayImage;
    private static int overlayImageGlId;

    /**
     * The mirrored overlay texture (hurt flash), read once per GL id. Static
     * content -- a white row and a red ramp -- so no refresh is needed.
     */
    public static GpuImage overlayImage(int glId) {
        if (glId == 0) {
            return overlayImage;
        }
        if (overlayImage != null && overlayImageGlId == glId) {
            return overlayImage;
        }
        GpuImage image = readTextureFromGl(glId);
        if (image != null) {
            if (overlayImage != null) {
                retiredImages.add(overlayImage);
                retiredImagesCountdown = 8;
            }
            overlayImage = image;
            overlayImageGlId = glId;
        }
        return overlayImage;
    }

    /**
     * Any registered set, for pipelines whose shader ignores the texture --
     * the descriptor slot still wants a valid set bound.
     */
    public static long anyTextureSet() {
        for (MirroredTexture texture : textures.values()) {
            if (texture.descriptorSet() != VK10.VK_NULL_HANDLE) {
                return texture.descriptorSet();
            }
        }
        return VK10.VK_NULL_HANDLE;
    }

    /** Rotate the arena and forget the frame. Presenter calls after present. */
    public static void endFrame() {
        draws.clear();
        arenaIndex = (arenaIndex + 1) % ARENA_SLOTS;
        arenaCursor = 0;
        // Font atlases and GUI sprite sheets grow and change on the GL side
        // after the first mirror -- glyphs appear as they are first typed. A
        // periodic re-read keeps the copies from fossilising; size changes
        // (a reallocated font texture) invalidate the entry for a lazy remake.
        frames++;
        if (frames % 60 == 0 && commands != null) {
            refreshTextures();
        }
        if (metalMode) {
            // Budgeted, not batched: each glGetTexImage drains the whole GL
            // pipeline, and a bulk refresh measured 106 ms on a modpack --
            // with the drain's cost surfacing in the game's own render time
            // right after the flip. Two textures per frame, round robin,
            // keeps every mirror fresh within a second without ever stalling.
            refreshMetalTexturesBudgeted(2);
            int pending = metalRetired.size();
            for (int i = 0; i < pending; i++) {
                long[] entry = metalRetired.pollFirst();
                if (entry[1] <= 1) {
                    com.novacraftshader.metal.MetalBridge.release(entry[0]);
                } else {
                    entry[1]--;
                    metalRetired.addLast(entry);
                }
            }
        }
    }

    /**
     * The Metal twin of {@link #refreshTextures}: re-read every mirrored GL
     * texture so font atlases and animated sprites stay current; a size change
     * means the GL name was recycled, so the entry drops for a lazy remake.
     */
    private static int refreshCursor;

    private static void refreshMetalTexturesBudgeted(int budget) {
        long timing = MirrorTiming.begin();
        try {
            refreshMetalTexturesInner(budget);
        } finally {
            MirrorTiming.end("immediate.refreshTextures", timing);
        }
    }

    private static void refreshMetalTexturesInner(int budget) {
        if (metalTextures.isEmpty()) {
            return;
        }
        List<Integer> ids = new ArrayList<>(metalTextures.keySet());
        List<Integer> stale = new ArrayList<>();
        int count = Math.min(budget, ids.size());
        for (int i = 0; i < count; i++) {
            Integer id = ids.get(refreshCursor++ % ids.size());
            long[] mirrored = metalTextures.get(id);
            Map.Entry<Integer, long[]> entry = Map.entry(id, mirrored);
            int previous = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
            try {
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, entry.getKey());
                int width = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0,
                        GL11.GL_TEXTURE_WIDTH);
                int height = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0,
                        GL11.GL_TEXTURE_HEIGHT);
                if (width != mirrored[1] || height != mirrored[2]) {
                    stale.add(entry.getKey());
                    continue;
                }
                ByteBuffer pixels = MemoryUtil.memAlloc(width * height * 4);
                try {
                    GL11.glGetTexImage(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA,
                            GL11.GL_UNSIGNED_BYTE, pixels);
                    com.novacraftshader.metal.MetalBridge.textureUpload(
                            mirrored[0], width, height,
                            MemoryUtil.memAddress(pixels));
                } finally {
                    MemoryUtil.memFree(pixels);
                }
            } finally {
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, previous);
            }
        }
        for (Integer id : stale) {
            long[] removed = metalTextures.remove(id);
            if (removed != null) {
                metalRetired.addLast(new long[]{removed[0], METAL_RETIRE_FRAMES});
            }
        }
    }

    /** The current Metal arena slot with room for {@code more} bytes. */
    private static long[] metalArenaFor(int more) {
        long[] arena = metalArenas[arenaIndex];
        long needed = arenaCursor + more;
        if (arena != null && needed <= arena[2]) {
            return arena;
        }
        long capacity = arena == null ? INITIAL_ARENA_BYTES : arena[2];
        while (capacity < needed) {
            capacity *= 2;
        }
        long grown = com.novacraftshader.metal.MetalBridge.createSharedBuffer(capacity);
        if (grown == 0) {
            return null;
        }
        long contents = com.novacraftshader.metal.MetalBridge.bufferContents(grown);
        if (arena != null) {
            if (arenaCursor > 0) {
                MemoryUtil.memCopy(arena[1], contents, arenaCursor);
            }
            // Frames in flight may still read the old buffer; age it out.
            metalRetired.addLast(new long[]{arena[0], METAL_RETIRE_FRAMES});
        }
        long[] entry = {grown, contents, capacity};
        metalArenas[arenaIndex] = entry;
        return entry;
    }

    private static final List<GpuImage> retiredImages = new ArrayList<>();
    private static int retiredImagesCountdown;

    private static void refreshTextures() {
        List<Integer> stale = new ArrayList<>();
        for (Map.Entry<Integer, MirroredTexture> entry : textures.entrySet()) {
            MirroredTexture mirrored = entry.getValue();
            int glId = entry.getKey();
            int previous = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
            try {
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, glId);
                int width = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0,
                        GL11.GL_TEXTURE_WIDTH);
                int height = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0,
                        GL11.GL_TEXTURE_HEIGHT);
                if (width != mirrored.image().width()
                        || height != mirrored.image().height()) {
                    // The GL name was reused for a different texture (font
                    // atlases reallocate, deleted ids recycle). Drop the entry
                    // so the next draw re-mirrors it; the image itself is
                    // parked briefly for frames still in flight.
                    stale.add(entry.getKey());
                    continue;
                }
                ByteBuffer pixels = MemoryUtil.memAlloc(width * height * 4);
                try {
                    GL11.glGetTexImage(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA,
                            GL11.GL_UNSIGNED_BYTE, pixels);
                    copyInto(mirrored.image(), pixels, width, height);
                } finally {
                    MemoryUtil.memFree(pixels);
                }
            } finally {
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, previous);
            }
        }
        finishRefresh(stale);
    }

    private static void copyInto(GpuImage image, ByteBuffer pixels, int width, int height) {
        LogicalDevice device = context.computeDevice();
        GpuBuffer staging = GpuBuffer.create(device, allocator, (long) width * height * 4,
                VK10.VK_BUFFER_USAGE_TRANSFER_SRC_BIT, DeviceMemory.Use.HOST_UPLOAD);
        if (staging == null) {
            return;
        }
        try {
            if (staging.write(pixels.duplicate().clear()) != null) {
                return;
            }
            commands.submit(commandBuffer -> {
                image.transition(commandBuffer,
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
        } finally {
            staging.close();
        }
    }

    /** For the TestController. */
    public static Map<String, Object> report() {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("installed", isInstalled());
        report.put("drawsThisFrame", draws.size());
        report.put("capturedMeshes", capturedMeshes);
        report.put("skippedMeshes", skippedMeshes);
        report.put("droppedForSpace", droppedForSpace);
        report.put("textures", textures.size());
        GpuBuffer arena = arenas[arenaIndex];
        report.put("arenaBytes", arena == null ? 0 : arena.size());
        return report;
    }

    // ---- internals ----

    /** The current arena with room for {@code more} bytes, growing if needed. */
    private static GpuBuffer arenaFor(int more) {
        GpuBuffer arena = arenas[arenaIndex];
        long needed = arenaCursor + more;
        if (arena != null && needed <= arena.size()) {
            return arena;
        }
        long capacity = arena == null ? INITIAL_ARENA_BYTES : arena.size();
        while (capacity < needed) {
            capacity *= 2;
        }
        GpuBuffer grown = GpuBuffer.create(context.computeDevice(), allocator, capacity,
                VK10.VK_BUFFER_USAGE_VERTEX_BUFFER_BIT, DeviceMemory.Use.HOST_UPLOAD);
        if (grown == null) {
            return null;
        }
        if (arena != null) {
            // Copy what this frame already wrote, then let the old buffer go:
            // this slot's previous use is ARENA_SLOTS frames old and long done.
            ByteBuffer copy = MemoryUtil.memAlloc((int) arenaCursor);
            try {
                copy.limit((int) arenaCursor);
                if (arenaCursor > 0 && arena.read(copy) == null) {
                    copy.flip();
                    grown.write(copy, 0);
                }
            } finally {
                MemoryUtil.memFree(copy);
            }
            arena.close();
        }
        arenas[arenaIndex] = grown;
        return grown;
    }

    /** Whether the texture read by {@link #readTextureFromGl} had clamped wrap. */
    private static boolean lastReadWasClamped;

    private static GpuImage readTextureFromGl(int glId) {
        int previous = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        ByteBuffer pixels = null;
        try {
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, glId);
            // Vulkan bakes wrap into the sampler, GL into the texture; carry
            // GL's setting across or a clamped shadow tiles into many circles.
            int wrap = GL11.glGetTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S);
            lastReadWasClamped = wrap != GL11.GL_REPEAT;
            int width = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0,
                    GL11.GL_TEXTURE_WIDTH);
            int height = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0,
                    GL11.GL_TEXTURE_HEIGHT);
            if (width <= 0 || height <= 0) {
                return null;
            }
            pixels = MemoryUtil.memAlloc(width * height * 4);
            GL11.glGetTexImage(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA,
                    GL11.GL_UNSIGNED_BYTE, pixels);
            return upload(pixels, width, height);
        } finally {
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, previous);
            if (pixels != null) {
                MemoryUtil.memFree(pixels);
            }
        }
    }

    private static void finishRefresh(List<Integer> stale) {
        for (Integer id : stale) {
            MirroredTexture removed = textures.remove(id);
            if (removed != null) {
                retiredImages.add(removed.image());
                retiredImagesCountdown = 8;
            }
        }
        if (!retiredImages.isEmpty() && --retiredImagesCountdown <= 0) {
            for (GpuImage image : retiredImages) {
                image.close();
            }
            retiredImages.clear();
        }
    }

    private static GpuImage upload(ByteBuffer pixels, int width, int height) {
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
        try {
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
                LOGGER.warn("Entity texture upload failed: {}", failure);
                image.close();
                return null;
            }
            return image;
        } finally {
            staging.close();
        }
    }
}
