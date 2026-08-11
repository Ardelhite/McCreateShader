package com.novacraftshader.integration;

import com.novacraftshader.core.CommandPool;
import com.novacraftshader.core.DeviceMemory;
import com.novacraftshader.core.GpuBuffer;
import com.novacraftshader.core.LogicalDevice;
import com.novacraftshader.core.VulkanContext;
import org.joml.Matrix4f;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK10;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Mirrors Sodium's terrain into Vulkan, the same way {@link TerrainMirror}
 * mirrors vanilla's: copy the bytes where they are produced, record the draws
 * where they are submitted, replay both.
 *
 * <p>Sodium's data model differs from vanilla's in two ways that shape this
 * class. Meshes live in <em>region arenas</em> -- one large GL buffer per
 * 8x4x8-section region, sections occupying ranges within it -- so the mirror
 * keys whole buffers by GL handle and writes at offsets, rather than keying
 * meshes. And draws arrive as multi-draw batches: arrays of (index count,
 * first index, base vertex) against one region buffer, with the section's
 * placement carried <em>inside the vertex data</em> (the draw id attribute),
 * so a whole region replays with a single push constant.
 *
 * <p>Deliberately free of Sodium types: the mixins that call in reduce
 * everything to primitives at the boundary, so this class loads and runs even
 * when Sodium is absent, and the pinned-version surface stays inside the
 * mixins themselves.
 *
 * <p>Arena resizes and compactions are followed by replaying Sodium's own
 * {@code copyBufferSubData} calls between the mirrors. Known gaps, accepted
 * for the first cut: translucent passes use Sodium's per-region sorted index
 * arenas and are skipped rather than mirrored; a GL handle reused after a
 * region unload aliases its predecessor until new uploads overwrite it.
 */
public final class SodiumTerrainMirror {

    private static final Logger LOGGER = LoggerFactory.getLogger(SodiumTerrainMirror.class);

    /** Frames a replaced arena mirror is kept for frames still in flight. */
    private static final int RETIRE_FRAMES = 8;

    /** One multi-draw batch against one region arena. */
    record RegionBatch(int bufferHandle, int indexBufferHandle, boolean translucent,
                       float offsetX, float offsetY, float offsetZ,
                       Matrix4f modelView, Matrix4f projection,
                       float[] fogColor, float fogStart, float fogEnd, float fogShape,
                       int[] indexCounts, int[] firstIndices, int[] baseVertices) {}

    private record Retired(GpuBuffer buffer, int framesLeft) {}

    private static VulkanContext context;
    private static DeviceMemory allocator;
    private static CommandPool commands;

    // Metal-backend storage: the same arenas as shared MTLBuffers, written
    // through their CPU-visible contents. Entries are {buffer, contents, size}.
    private static boolean metalMode;
    private static final Map<Integer, long[]> metalArenas = new HashMap<>();
    private static final ArrayDeque<long[]> metalRetired = new ArrayDeque<>();
    private static long metalQuadBuffer;
    private static long metalQuadContents;
    private static int metalQuadCapacity;

    /** Region arena mirrors, keyed by the GL buffer name Sodium uploads into. */
    private static final Map<Integer, GpuBuffer> arenas = new HashMap<>();
    private static final ArrayDeque<Retired> retired = new ArrayDeque<>();

    private static final List<RegionBatch> batches = new ArrayList<>();

    // Per-pass context, set by the render/setModelMatrixUniforms mixins and
    // consumed when the batch executes. Render thread only.
    private static Matrix4f passModelView;
    private static Matrix4f passProjection;
    private static boolean passTranslucent;
    private static float[] passFogColor = {0f, 0f, 0f, 0f};
    private static float passFogStart;
    private static float passFogEnd = 1e9f;
    private static float passFogShape;
    private static float regionOffsetX;
    private static float regionOffsetY;
    private static float regionOffsetZ;
    private static int regionBufferHandle;
    private static int regionIndexBufferHandle;

    private static long uploadedBytes;
    private static long uploads;
    private static long gpuCopies;
    private static long skippedTranslucentBatches;
    private static long capturedBatches;
    private static long arenaMisses;

    private SodiumTerrainMirror() {}

    public static void install(VulkanContext vulkanContext) {
        context = vulkanContext;
        LogicalDevice device = vulkanContext.computeDevice();
        if (device != null && device.isUsable()) {
            allocator = new DeviceMemory(device);
            commands = CommandPool.create(device);
        }
    }

    /** Metal backend: arenas live in shared MTLBuffers, no Vulkan involved. */
    public static void installMetal() {
        metalMode = true;
    }

    public static boolean isInstalled() {
        return allocator != null || metalMode;
    }

    public static boolean isMetalMode() {
        return metalMode;
    }

    public static void uninstall() {
        batches.clear();
        for (long[] arena : metalArenas.values()) {
            com.novacraftshader.metal.MetalBridge.release(arena[0]);
        }
        metalArenas.clear();
        while (!metalRetired.isEmpty()) {
            com.novacraftshader.metal.MetalBridge.release(metalRetired.pollFirst()[0]);
        }
        if (metalQuadBuffer != 0) {
            com.novacraftshader.metal.MetalBridge.release(metalQuadBuffer);
            metalQuadBuffer = 0;
            metalQuadCapacity = 0;
        }
        metalMode = false;
        for (GpuBuffer arena : arenas.values()) {
            arena.close();
        }
        arenas.clear();
        while (!retired.isEmpty()) {
            retired.pollFirst().buffer().close();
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

    // ---- called from the mixins ----

    /** Sodium is staging mesh bytes into a region arena; mirror them. */
    public static void captureUpload(int bufferHandle, ByteBuffer data, long offset) {
        if (metalMode) {
            int length = data.remaining();
            long[] arena = metalArenaFor(bufferHandle, offset + length);
            if (arena != null) {
                MemoryUtil.memCopy(MemoryUtil.memAddress(data),
                        arena[1] + offset, length);
                uploads++;
                uploadedBytes += length;
            }
            return;
        }
        if (allocator == null) {
            return;
        }
        int length = data.remaining();
        GpuBuffer arena = arenaFor(bufferHandle, offset + length);
        if (arena == null) {
            return;
        }
        if (arena.write(data.duplicate(), offset) == null) {
            uploads++;
            uploadedBytes += length;
        }
    }

    /**
     * Sodium copied bytes GPU-side between buffers (arena resize/compaction);
     * replay the move between the mirrors so keys and offsets stay true.
     */
    public static void captureCopy(int srcHandle, int dstHandle,
                                   long readOffset, long writeOffset, long bytes) {
        if (metalMode) {
            long[] source = metalArenas.get(srcHandle);
            if (source == null || bytes <= 0) {
                return;
            }
            long[] destination = metalArenaFor(dstHandle, writeOffset + bytes);
            if (destination != null) {
                MemoryUtil.memCopy(source[1] + readOffset,
                        destination[1] + writeOffset, bytes);
                gpuCopies++;
            }
            return;
        }
        if (allocator == null || bytes <= 0) {
            return;
        }
        GpuBuffer source = arenas.get(srcHandle);
        if (source == null) {
            return;
        }
        GpuBuffer destination = arenaFor(dstHandle, writeOffset + bytes);
        if (destination == null) {
            return;
        }
        ByteBuffer scratch = MemoryUtil.memAlloc((int) bytes);
        try {
            // GpuBuffer.read starts at offset zero, so read through the copy
            // region and slice off the tail we need.
            ByteBuffer whole = MemoryUtil.memAlloc((int) (readOffset + bytes));
            try {
                if (source.read(whole) != null) {
                    return;
                }
                whole.position((int) readOffset).limit((int) (readOffset + bytes));
                scratch.put(whole).flip();
            } finally {
                MemoryUtil.memFree(whole);
            }
            destination.write(scratch, writeOffset);
            gpuCopies++;
        } finally {
            MemoryUtil.memFree(scratch);
        }
    }

    /** A terrain pass is starting; remember its matrices and kind. */
    public static void beginPass(Matrix4f modelView, Matrix4f projection,
                                 boolean translucent,
                                 float[] fogColor, float fogStart, float fogEnd,
                                 float fogShape) {
        passModelView = modelView;
        passProjection = projection;
        passTranslucent = translucent;
        // Clone here: the caller may hand over RenderSystem's live array, and
        // array clone() inside a mixin body trips the mixin transformer.
        passFogColor = fogColor.clone();
        passFogStart = fogStart;
        passFogEnd = fogEnd;
        passFogShape = fogShape;
    }

    /** The next batch will draw this region at this camera-relative offset. */
    public static void setRegion(int geometryBufferHandle, int indexBufferHandle,
                                 float offsetX, float offsetY, float offsetZ) {
        regionBufferHandle = geometryBufferHandle;
        regionIndexBufferHandle = indexBufferHandle;
        regionOffsetX = offsetX;
        regionOffsetY = offsetY;
        regionOffsetZ = offsetZ;
    }

    /** A multi-draw batch is being executed; record it for the presenter. */
    public static void captureBatch(int size, long pElementCount, long pElementPointer,
                                    long pBaseVertex) {
        if (!isInstalled() || passModelView == null || size <= 0) {
            return;
        }
        if (passTranslucent && regionIndexBufferHandle == 0) {
            // A translucent batch with no index arena to read from.
            skippedTranslucentBatches++;
            return;
        }
        int[] counts = new int[size];
        int[] firstIndices = new int[size];
        int[] baseVertices = new int[size];
        for (int i = 0; i < size; i++) {
            counts[i] = MemoryUtil.memGetInt(pElementCount + 4L * i);
            // Element "pointers" are byte offsets into the shared quad index
            // buffer; ours uses the same sequential u32 layout.
            firstIndices[i] = (int) (MemoryUtil.memGetLong(pElementPointer + 8L * i) / 4L);
            baseVertices[i] = MemoryUtil.memGetInt(pBaseVertex + 4L * i);
        }

        if (!passTranslucent) {
            // Opaque batches index through the shared quad buffer; grow ours
            // to cover them. Translucent indices live in the region's own
            // (mirrored) index arena instead.
            int maxIndex = 0;
            for (int i = 0; i < size; i++) {
                maxIndex = Math.max(maxIndex, firstIndices[i] + counts[i]);
            }
            if (metalMode) {
                ensureMetalQuadCapacity((maxIndex + 5) / 6);
            } else {
                TerrainMirror.ensureQuadCapacity((maxIndex + 5) / 6);
            }
        }

        capturedBatches++;
        batches.add(new RegionBatch(regionBufferHandle, regionIndexBufferHandle,
                passTranslucent, regionOffsetX, regionOffsetY, regionOffsetZ,
                new Matrix4f(passModelView), new Matrix4f(passProjection),
                passFogColor, passFogStart, passFogEnd, passFogShape,
                counts, firstIndices, baseVertices));
    }

    // ---- consumed by the presenter ----

    public static List<RegionBatch> batches() {
        return batches;
    }

    public static GpuBuffer arena(int bufferHandle) {
        GpuBuffer arena = arenas.get(bufferHandle);
        if (arena == null) {
            arenaMisses++;
        }
        return arena;
    }

    /** The Metal arena for a region, or null. Entries are {buffer, contents, size}. */
    public static long[] metalArena(int bufferHandle) {
        long[] arena = metalArenas.get(bufferHandle);
        if (arena == null) {
            arenaMisses++;
        }
        return arena;
    }

    public static long metalQuadIndexBuffer() {
        return metalQuadBuffer;
    }

    /** Forget the frame and age retired arenas. Called every flip. */
    public static void endFrame() {
        batches.clear();
        passModelView = null;
        passProjection = null;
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
        int pending = retired.size();
        for (int i = 0; i < pending; i++) {
            Retired entry = retired.pollFirst();
            if (entry.framesLeft() <= 1) {
                entry.buffer().close();
            } else {
                retired.addLast(new Retired(entry.buffer(), entry.framesLeft() - 1));
            }
        }
    }

    public static Map<String, Object> report() {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("installed", isInstalled());
        report.put("arenas", arenas.size());
        report.put("uploads", uploads);
        report.put("uploadedBytes", uploadedBytes);
        report.put("batchesThisFrame", batches.size());
        report.put("gpuCopies", gpuCopies);
        report.put("capturedBatches", capturedBatches);
        report.put("arenaMisses", arenaMisses);
        report.put("skippedTranslucentBatches", skippedTranslucentBatches);
        return report;
    }

    // ---- internals ----

    private static long[] metalArenaFor(int bufferHandle, long needed) {
        long[] arena = metalArenas.get(bufferHandle);
        if (arena != null && needed <= arena[2]) {
            return arena;
        }
        long capacity = arena == null ? 1 << 20 : arena[2];
        while (capacity < needed) {
            capacity *= 2;
        }
        long grown = com.novacraftshader.metal.MetalBridge.createSharedBuffer(capacity);
        if (grown == 0) {
            return null;
        }
        long contents = com.novacraftshader.metal.MetalBridge.bufferContents(grown);
        if (arena != null) {
            MemoryUtil.memCopy(arena[1], contents, arena[2]);
            metalRetired.addLast(new long[]{arena[0], RETIRE_FRAMES});
        }
        long[] entry = {grown, contents, capacity};
        metalArenas.put(bufferHandle, entry);
        return entry;
    }

    private static void ensureMetalQuadCapacity(int quads) {
        if (quads <= metalQuadCapacity) {
            return;
        }
        int capacity = Math.max(quads, Math.max(4096, metalQuadCapacity * 2));
        long grown = com.novacraftshader.metal.MetalBridge.createSharedBuffer(
                (long) capacity * 6 * Integer.BYTES);
        if (grown == 0) {
            return;
        }
        long contents = com.novacraftshader.metal.MetalBridge.bufferContents(grown);
        long cursor = contents;
        for (int quad = 0; quad < capacity; quad++) {
            int base = quad * 4;
            MemoryUtil.memPutInt(cursor, base);
            MemoryUtil.memPutInt(cursor + 4, base + 1);
            MemoryUtil.memPutInt(cursor + 8, base + 2);
            MemoryUtil.memPutInt(cursor + 12, base + 2);
            MemoryUtil.memPutInt(cursor + 16, base + 3);
            MemoryUtil.memPutInt(cursor + 20, base);
            cursor += 24;
        }
        if (metalQuadBuffer != 0) {
            metalRetired.addLast(new long[]{metalQuadBuffer, RETIRE_FRAMES});
        }
        metalQuadBuffer = grown;
        metalQuadContents = contents;
        metalQuadCapacity = capacity;
    }

    /** The mirror for a region arena, grown to hold {@code needed} bytes. */
    private static GpuBuffer arenaFor(int bufferHandle, long needed) {
        GpuBuffer arena = arenas.get(bufferHandle);
        if (arena != null && needed <= arena.size()) {
            return arena;
        }
        long capacity = arena == null ? 1 << 20 : arena.size();
        while (capacity < needed) {
            capacity *= 2;
        }
        LogicalDevice device = context.computeDevice();
        GpuBuffer grown = GpuBuffer.create(device, allocator, capacity,
                VK10.VK_BUFFER_USAGE_VERTEX_BUFFER_BIT
                        | VK10.VK_BUFFER_USAGE_INDEX_BUFFER_BIT,
                DeviceMemory.Use.HOST_UPLOAD);
        if (grown == null) {
            return null;
        }
        if (arena != null) {
            // Carry the bytes already mirrored; the old buffer may still be
            // read by frames in flight, so it retires rather than closes.
            ByteBuffer copy = MemoryUtil.memAlloc((int) arena.size());
            try {
                if (arena.read(copy) == null) {
                    copy.flip();
                    grown.write(copy, 0);
                }
            } finally {
                MemoryUtil.memFree(copy);
            }
            retired.addLast(new Retired(arena, RETIRE_FRAMES));
        }
        arenas.put(bufferHandle, grown);
        return grown;
    }
}
