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
