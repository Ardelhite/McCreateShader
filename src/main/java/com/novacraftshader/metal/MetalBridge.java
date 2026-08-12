package com.novacraftshader.metal;

import com.novacraftshader.DevMode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The Java face of the native Metal bridge (unified plan B3).
 *
 * <p>The first slice of the Native Metal backend: load the dylib, create the
 * device and a command queue, and prove a command buffer round-trips. The
 * encoder surface that will replay the presenter's pass list grows behind
 * these same statics; nothing here is reachable outside a dev run.
 *
 * <p>Ownership follows the bridge's rule: every handle returned from native
 * is retained there and freed only by {@link #close()} on the render thread.
 */
public final class MetalBridge {

    private static final Logger LOGGER = LoggerFactory.getLogger(MetalBridge.class);

    private static boolean loaded;
    private static String loadError;
    private static long device;
    private static long queue;

    private MetalBridge() {}

    private static native long nCreateDevice();
    private static native String nDeviceName(long device);
    private static native long nCreateCommandQueue(long device);
    private static native boolean nProbeSubmit(long queue);
    private static native boolean nSupportsFamilyApple7(long device);
    private static native void nRelease(long handle);
    private static native long nCreateSkyPipeline(long device);
    private static native long nCreateSharedBuffer(long device, long bytes);
    private static native long nBufferContents(long buffer);
    private static native boolean nEncodeSkyFrame(long queue, long layer,
                                                  long pipeline, long buffer,
                                                  int vertexCount);
    // The frame-scoped surface for multi-pass replay; consumed by the
    // terrain integration that follows the sky slice.
    static native long nCreateDepthTexture(long device, int width, int height);
    static native long nCreateRgbaTexture(long device, int width, int height);
    static native long nCreateRgbaTextureMipmapped(long device, int width, int height);
    static native void nTextureUploadRegion(long texture, int x, int y, int width,
                                            int height, long dataAddress,
                                            long sourceRowBytes);
    static native void nGenerateMipmaps(long queue, long texture);
    static native void nTextureUpload(long texture, int width, int height,
                                      long dataAddress);
    static native long nCreateSodiumPipeline(long device, boolean translucent);
    static native long nCreateTerrainPipeline(long device, boolean translucent);
    static native long nCreateImmediatePipeline(long device, int kind);
    static native long nCreateSamplerState(long device, boolean clamp);
    static native long nCreateDepthState(long device, boolean writeDepth,
                                         boolean testDepth);
    static native long nBeginFrame(long queue, long layer);
    static native void nBeginRenderPass(long context, long depthTexture);
    // GPU frustum culling + indirect draw (B4).
    static native long nCreateCullPipeline(long device);
    static native long nCreateIcbTerrainPipeline(long device, boolean translucent);
    static native long nCreateIcb(long device, int maxCommands);
    static native long nBufferGpuAddress(long buffer);
    static native long nTextureGpuId(long texture);
    static native long nIcbGpuId(long icb);
    static native void nDispatchCull(long context, long cullPipeline, long icb,
                                     long drawRefsBuffer, long paramsAddress,
                                     int paramsBytes, int count);
    static native void nExecuteIcb(long context, long pipeline, long depthState,
                                   long icb, int base, int count,
                                   long[] residencyBuffers,
                                   long[] residencyTextures);
    static native void nEncodeSkyPass(long context, long pipeline, long depthState,
                                      long buffer, int vertexCount);
    static native void nEncodeSodiumBatch(long context, long pipeline,
                                          long depthState, long vertexBuffer,
                                          long indexBuffer, long atlas,
                                          long lightmap, long constantsAddress,
                                          int constantsBytes, int[] indexCounts,
                                          int[] firstIndices, int[] baseVertices);
    static native void nEncodeImmediateDraw(long context, long pipeline,
                                            long depthState, long vertexBuffer,
                                            long vertexOffset, long indexBuffer,
                                            int indexCount, long texture,
                                            long lightmap, long overlay,
                                            long sampler, long constantsAddress,
                                            int constantsBytes);
    static native void nEndFrame(long context);
    static native double nLastGpuMs();

    /** Load the dylib and bring up device + queue. Idempotent. */
    public static synchronized boolean ensureLoaded() {
        if (loaded || loadError != null) {
            return loaded;
        }
        if (!DevMode.isDevBuild()) {
            loadError = "dev builds only";
            return false;
        }
        String path = System.getProperty("novacraftshader.metal.bridge");
        if (path == null || path.isBlank()) {
            loadError = "novacraftshader.metal.bridge is not set";
            return false;
        }
        try {
            System.load(path);
            device = nCreateDevice();
            if (device == 0) {
                loadError = "MTLCreateSystemDefaultDevice returned nil";
                return false;
            }
            queue = nCreateCommandQueue(device);
            if (queue == 0) {
                loadError = "newCommandQueue returned nil";
                return false;
            }
            loaded = true;
            LOGGER.info("Native Metal bridge up: {}", nDeviceName(device));
            return true;
        } catch (Throwable t) {
            loadError = t.toString();
            LOGGER.error("Native Metal bridge failed to load", t);
            return false;
        }
    }

    /** What the bridge knows, for the TestController. */
    public static synchronized Map<String, Object> probe() {
        Map<String, Object> report = new LinkedHashMap<>();
        boolean up = ensureLoaded();
        report.put("loaded", up);
        report.put("loadError", loadError);
        if (up) {
            report.put("device", nDeviceName(device));
            report.put("apple7", nSupportsFamilyApple7(device));
            report.put("submitProbe", nProbeSubmit(queue));
        }
        return report;
    }

    /** The retained MTLDevice handle, for layer.device assignment. */
    public static synchronized long deviceHandle() {
        return ensureLoaded() ? device : 0;
    }

    /** The sky render pipeline state, created on first use. 0 on failure. */
    public static synchronized long skyPipeline() {
        if (!ensureLoaded()) {
            return 0;
        }
        return nCreateSkyPipeline(device);
    }

    /** A shared-storage MTLBuffer; write through {@link #bufferContents}. */
    public static synchronized long createSharedBuffer(long bytes) {
        return ensureLoaded() ? nCreateSharedBuffer(device, bytes) : 0;
    }

    /** The CPU address of a shared buffer's contents. */
    public static long bufferContents(long buffer) {
        return nBufferContents(buffer);
    }

    /** Encode and present one sky frame. False = no drawable this instant. */
    public static boolean encodeSkyFrame(long layer, long pipeline, long buffer,
                                         int vertexCount) {
        return nEncodeSkyFrame(queue, layer, pipeline, buffer, vertexCount);
    }

    // ---- frame-scoped replay wrappers ----

    public static long createDepthTexture(int width, int height) {
        return ensureLoaded() ? nCreateDepthTexture(device, width, height) : 0;
    }

    public static long createRgbaTexture(int width, int height) {
        return ensureLoaded() ? nCreateRgbaTexture(device, width, height) : 0;
    }

    /** A mipmapped RGBA texture; regenerate mips after level-0 updates. */
    public static long createRgbaTextureMipmapped(int width, int height) {
        return ensureLoaded() ? nCreateRgbaTextureMipmapped(device, width, height) : 0;
    }

    public static void textureUploadRegion(long texture, int x, int y, int width,
                                           int height, long dataAddress,
                                           long sourceRowBytes) {
        nTextureUploadRegion(texture, x, y, width, height, dataAddress,
                sourceRowBytes);
    }

    public static void generateMipmaps(long texture) {
        nGenerateMipmaps(queue, texture);
    }

    public static void textureUpload(long texture, int width, int height,
                                     long dataAddress) {
        nTextureUpload(texture, width, height, dataAddress);
    }

    public static long createSodiumPipeline(boolean translucent) {
        return ensureLoaded() ? nCreateSodiumPipeline(device, translucent) : 0;
    }

    /** The vanilla BLOCK-format terrain pipeline. */
    public static long createTerrainPipeline(boolean translucent) {
        return ensureLoaded() ? nCreateTerrainPipeline(device, translucent) : 0;
    }

    public static long createDepthState(boolean writeDepth, boolean testDepth) {
        return ensureLoaded() ? nCreateDepthState(device, writeDepth, testDepth) : 0;
    }

    /** One immediate pipeline by EntityPipeline.Kind ordinal. */
    public static long createImmediatePipeline(int kind) {
        return ensureLoaded() ? nCreateImmediatePipeline(device, kind) : 0;
    }

    public static long createSamplerState(boolean clamp) {
        return ensureLoaded() ? nCreateSamplerState(device, clamp) : 0;
    }

    public static long beginFrame(long layer) {
        return nBeginFrame(queue, layer);
    }

    public static void beginRenderPass(long context, long depthTexture) {
        nBeginRenderPass(context, depthTexture);
    }

    // ---- GPU culling + indirect draw ----

    public static long createCullPipeline() {
        return ensureLoaded() ? nCreateCullPipeline(device) : 0;
    }

    public static long createIcbTerrainPipeline(boolean translucent) {
        return ensureLoaded() ? nCreateIcbTerrainPipeline(device, translucent) : 0;
    }

    public static long createIcb(int maxCommands) {
        return ensureLoaded() ? nCreateIcb(device, maxCommands) : 0;
    }

    public static long bufferGpuAddress(long buffer) {
        return nBufferGpuAddress(buffer);
    }

    public static long textureGpuId(long texture) {
        return nTextureGpuId(texture);
    }

    public static long icbGpuId(long icb) {
        return nIcbGpuId(icb);
    }

    public static void dispatchCull(long context, long cullPipeline, long icb,
                                    long drawRefsBuffer, long paramsAddress,
                                    int paramsBytes, int count) {
        nDispatchCull(context, cullPipeline, icb, drawRefsBuffer, paramsAddress,
                paramsBytes, count);
    }

    public static void executeIcb(long context, long pipeline, long depthState,
                                  long icb, int base, int count,
                                  long[] residencyBuffers, long[] residencyTextures) {
        nExecuteIcb(context, pipeline, depthState, icb, base, count,
                residencyBuffers, residencyTextures);
    }

    public static void encodeSkyPass(long context, long pipeline, long depthState,
                                     long buffer, int vertexCount) {
        nEncodeSkyPass(context, pipeline, depthState, buffer, vertexCount);
    }

    public static void encodeSodiumBatch(long context, long pipeline, long depthState,
                                         long vertexBuffer, long indexBuffer,
                                         long atlas, long lightmap,
                                         long constantsAddress, int constantsBytes,
                                         int[] indexCounts, int[] firstIndices,
                                         int[] baseVertices) {
        nEncodeSodiumBatch(context, pipeline, depthState, vertexBuffer, indexBuffer,
                atlas, lightmap, constantsAddress, constantsBytes,
                indexCounts, firstIndices, baseVertices);
    }

    public static void encodeImmediateDraw(long context, long pipeline,
                                           long depthState, long vertexBuffer,
                                           long vertexOffset, long indexBuffer,
                                           int indexCount, long texture,
                                           long lightmap, long overlay,
                                           long sampler,
                                           long constantsAddress, int constantsBytes) {
        nEncodeImmediateDraw(context, pipeline, depthState, vertexBuffer,
                vertexOffset, indexBuffer, indexCount, texture, lightmap,
                overlay, sampler, constantsAddress, constantsBytes);
    }

    public static void endFrame(long context) {
        nEndFrame(context);
    }

    /** GPU time of the most recently completed frame, in milliseconds. */
    public static double lastGpuMs() {
        return nLastGpuMs();
    }

    /** Release a native handle obtained from this bridge. Render thread. */
    public static void release(long handle) {
        nRelease(handle);
    }

    /** Release native objects. Render thread. */
    public static synchronized void close() {
        if (queue != 0) {
            nRelease(queue);
            queue = 0;
        }
        if (device != 0) {
            nRelease(device);
            device = 0;
        }
        loaded = false;
    }
}
