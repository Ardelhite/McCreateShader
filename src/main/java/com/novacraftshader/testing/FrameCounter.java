package com.novacraftshader.testing;

import com.novacraftshader.diagnostics.ValidationMessageCollector;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Counts rendered frames and client ticks.
 *
 * <p>Two things need this. A validation message is far more useful when it says
 * which frame produced it, and a screenshot is only comparable if it was taken
 * a fixed number of frames after the scene was set up -- which means something
 * has to be counting.
 *
 * <p>Minecraft exposes no frame counter of its own, so this keeps one.
 */
public final class FrameCounter {

    private static final AtomicLong FRAMES = new AtomicLong();
    private static final AtomicLong TICKS = new AtomicLong();

    private FrameCounter() {}

    /** Start counting. Call once, with the game event bus. */
    public static void register(IEventBus gameBus) {
        gameBus.addListener(FrameCounter::onRenderFrame);
        gameBus.addListener(FrameCounter::onClientTick);
    }

    /** Frames rendered since the game started. */
    public static long frame() {
        return FRAMES.get();
    }

    /** Client ticks since the game started. */
    public static long tick() {
        return TICKS.get();
    }

    private static void onRenderFrame(RenderFrameEvent.Post event) {
        // Published so validation messages can be attributed to a frame.
        ValidationMessageCollector.setCurrentFrame(FRAMES.incrementAndGet());
        FrameTimeRecorder.onFrame();
    }

    private static void onClientTick(ClientTickEvent.Post event) {
        TICKS.incrementAndGet();
    }
}
