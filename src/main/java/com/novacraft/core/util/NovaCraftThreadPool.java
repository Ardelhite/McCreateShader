package com.novacraft.core.util;

import com.novacraft.forge.ForgeConfigBridge;
import com.novacraft.core.util.PlatformDetector;
import com.novacraft.client.platform.AppleSiliconScheduler;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Central thread pool management with QoS-aware thread creation.
 * Provides separate pools for render/chunk building (P-core targeted)
 * and I/O operations (E-core targeted) on Apple Silicon.
 */
public final class NovaCraftThreadPool {

    private static final Logger LOGGER = LogUtils.getLogger();

    private static volatile ExecutorService renderPool;
    private static volatile ExecutorService ioPool;
    private static volatile ScheduledExecutorService backgroundPool;
    private static volatile boolean initialized = false;

    private NovaCraftThreadPool() {}

    /**
     * Initialize thread pools based on config and platform.
     * Must be called after config is loaded.
     */
    public static synchronized void initialize() {
        if (initialized) return;

        AppleSiliconScheduler.initialize();

        int renderThreads = resolveRenderThreadCount();
        int ioThreads = resolveIOThreadCount();

        renderPool = new ThreadPoolExecutor(
                renderThreads, renderThreads,
                60L, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(256),
                new MccsThreadFactory("mccs-render", ThreadQoS.CHUNK_BUILD),
                new ThreadPoolExecutor.CallerRunsPolicy()
        );

        ioPool = new ThreadPoolExecutor(
                ioThreads, ioThreads,
                60L, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(128),
                new MccsThreadFactory("mccs-io", ThreadQoS.IO),
                new ThreadPoolExecutor.CallerRunsPolicy()
        );

        backgroundPool = Executors.newScheduledThreadPool(1,
                new MccsThreadFactory("mccs-bg", ThreadQoS.BACKGROUND));

        initialized = true;

        LOGGER.info("Thread pools initialized: render={} threads, io={} threads (AppleSilicon={})",
                renderThreads, ioThreads, PlatformDetector.isAppleSilicon());
    }

    /**
     * Get the render/chunk build thread pool (P-core targeted on Apple Silicon).
     */
    public static ExecutorService getRenderPool() {
        ensureInitialized();
        return renderPool;
    }

    /**
     * Get the I/O thread pool (E-core targeted on Apple Silicon).
     */
    public static ExecutorService getIOPool() {
        ensureInitialized();
        return ioPool;
    }

    /**
     * Get the background scheduled executor.
     */
    public static ScheduledExecutorService getBackgroundPool() {
        ensureInitialized();
        return backgroundPool;
    }

    /**
     * Submit a task to the appropriate pool based on QoS level.
     */
    public static Future<?> submit(Runnable task, ThreadQoS qos) {
        return switch (qos) {
            case RENDER, CHUNK_BUILD -> getRenderPool().submit(task);
            case IO -> getIOPool().submit(task);
            case BACKGROUND -> getBackgroundPool().submit(task);
        };
    }

    /**
     * Submit a callable to the appropriate pool based on QoS level.
     */
    public static <T> Future<T> submit(Callable<T> task, ThreadQoS qos) {
        return switch (qos) {
            case RENDER, CHUNK_BUILD -> getRenderPool().submit(task);
            case IO -> getIOPool().submit(task);
            case BACKGROUND -> getBackgroundPool().submit(task);
        };
    }

    /**
     * Shutdown all thread pools gracefully.
     */
    public static synchronized void shutdown() {
        if (!initialized) return;

        LOGGER.info("Shutting down thread pools...");
        shutdownPool(renderPool, "render");
        shutdownPool(ioPool, "io");
        shutdownPool(backgroundPool, "background");
        initialized = false;
    }

    private static void shutdownPool(ExecutorService pool, String name) {
        if (pool == null) return;
        pool.shutdown();
        try {
            if (!pool.awaitTermination(5, TimeUnit.SECONDS)) {
                pool.shutdownNow();
                LOGGER.warn("Thread pool '{}' did not terminate gracefully", name);
            }
        } catch (InterruptedException e) {
            pool.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    private static void ensureInitialized() {
        if (!initialized) {
            initialize();
        }
    }

    private static int resolveRenderThreadCount() {
        int configured = ForgeConfigBridge.THREADING.renderThreadCount.get();
        if (configured > 0) return configured;
        return AppleSiliconScheduler.getOptimalRenderThreads();
    }

    private static int resolveIOThreadCount() {
        int configured = ForgeConfigBridge.THREADING.ioThreadCount.get();
        if (configured > 0) return configured;
        return AppleSiliconScheduler.getOptimalIOThreads();
    }

    /**
     * Thread factory that applies QoS hints and naming conventions.
     */
    static final class MccsThreadFactory implements ThreadFactory {
        private final String prefix;
        private final ThreadQoS qos;
        private final AtomicInteger counter = new AtomicInteger(0);

        MccsThreadFactory(String prefix, ThreadQoS qos) {
            this.prefix = prefix;
            this.qos = qos;
        }

        @Override
        public Thread newThread(Runnable r) {
            Thread thread = new Thread(r, prefix + "-" + counter.getAndIncrement());
            thread.setDaemon(true);
            AppleSiliconScheduler.applyQoS(thread, qos);
            return thread;
        }
    }
}
