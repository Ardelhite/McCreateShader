package com.novacraftshader.integration;

import org.lwjgl.opengl.GL11;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Routes incremental GL texture uploads to whichever backend mirrors that
 * texture. A consumer registers a GL id; from then on every
 * {@code glTexSubImage2D} against it lands as a region copy at the moment the
 * source bytes exist -- no readback. The 8192x8192 modpack atlas measured 256
 * MB per full readback; its animation frames are a few kilobytes.
 */
public final class TextureUpdateMirror {

    /** One registered destination: a Metal texture in shared storage. */
    private record Target(long metalTexture, int width, int height) {}

    private static final Map<Integer, Target> targets = new ConcurrentHashMap<>();
    private static volatile boolean anyRegistered;
    private static long regionsMirrored;
    private static long bytesMirrored;
    /** GL ids that saw an update this frame; consumers poll and clear. */
    private static final Map<Integer, Boolean> dirty = new ConcurrentHashMap<>();

    private TextureUpdateMirror() {}

    /** Mirror {@code glId}'s sub-uploads into a shared-storage MTLTexture. */
    public static void register(int glId, long metalTexture, int width, int height) {
        targets.put(glId, new Target(metalTexture, width, height));
        anyRegistered = true;
    }

    public static void unregister(int glId) {
        targets.remove(glId);
        anyRegistered = !targets.isEmpty();
    }

    public static void clear() {
        targets.clear();
        dirty.clear();
        anyRegistered = false;
    }

    /** Whether the texture updated since the last call; clears the flag. */
    public static boolean pollDirty(int glId) {
        return dirty.remove(glId) != null;
    }

    /** Render thread, from the GlStateManager mixin. */
    public static void capture(int target, int level, int x, int y,
                               int width, int height, int format, int type,
                               long pixels) {
        long timing = MirrorTiming.begin();
        try {
            captureInner(target, level, x, y, width, height, format, type, pixels);
        } finally {
            MirrorTiming.end("texSubImage.capture", timing);
        }
    }

    private static void captureInner(int target, int level, int x, int y,
                                     int width, int height, int format, int type,
                                     long pixels) {
        if (!anyRegistered || target != GL11.GL_TEXTURE_2D || level != 0
                || pixels == 0 || width <= 0 || height <= 0) {
            return;
        }
        int glId = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        Target destination = targets.get(glId);
        if (destination == null) {
            return;
        }
        if (format != GL11.GL_RGBA || type != GL11.GL_UNSIGNED_BYTE) {
            // An upload this mirror cannot decode: fall back to marking the
            // whole texture stale so the consumer can do a full refresh.
            dirty.put(glId, Boolean.TRUE);
            return;
        }
        // The unpack state describes the source row layout; vanilla's
        // NativeImage uploads set a row length of the full image width.
        int rowLength = GL11.glGetInteger(org.lwjgl.opengl.GL12.GL_UNPACK_ROW_LENGTH);
        int skipPixels = GL11.glGetInteger(org.lwjgl.opengl.GL12.GL_UNPACK_SKIP_PIXELS);
        int skipRows = GL11.glGetInteger(org.lwjgl.opengl.GL12.GL_UNPACK_SKIP_ROWS);
        long sourceRowBytes = 4L * (rowLength > 0 ? rowLength : width);
        long source = pixels + skipRows * sourceRowBytes + skipPixels * 4L;

        // replaceRegion accepts the strided source rows directly; the copy
        // happens once, straight into the texture.
        com.novacraftshader.metal.MetalBridge.textureUploadRegion(
                destination.metalTexture(), x, y, width, height,
                source, sourceRowBytes);
        dirty.put(glId, Boolean.TRUE);
        regionsMirrored++;
        bytesMirrored += 4L * width * height;
    }

    public static Map<String, Object> report() {
        Map<String, Object> report = new java.util.LinkedHashMap<>();
        report.put("registered", targets.size());
        report.put("regionsMirrored", regionsMirrored);
        report.put("bytesMirrored", bytesMirrored);
        return report;
    }
}
