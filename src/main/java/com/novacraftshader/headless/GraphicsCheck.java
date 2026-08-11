package com.novacraftshader.headless;

import com.novacraftshader.core.RenderTarget;
import com.novacraftshader.core.VulkanContext;
import com.novacraftshader.graphics.SceneRenderer;
import com.novacraftshader.graphics.TestScene;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.Deflater;

/**
 * Renders the test scene and checks it pixel by pixel.
 *
 * <p>Two things are being established. That the graphics path works at all --
 * attachments, vertex input, rasterisation, the depth test -- and that both
 * ways of setting up rendering produce the same image.
 *
 * <p>The second matters because dynamic rendering and render passes are
 * different enough to disagree. Every machine this is developed and tested on
 * supports dynamic rendering, so the render pass path would otherwise never
 * run until it met a device that needed it.
 */
final class GraphicsCheck {

    private static final Logger LOGGER = LoggerFactory.getLogger(GraphicsCheck.class);

    private GraphicsCheck() {}

    /**
     * @param passed        whether every expectation held on both paths
     * @param detail        one-line summary
     * @param modes         the rendering paths that ran
     * @param identical     whether both paths produced the same pixels
     * @param failures      what went wrong, empty on success
     * @param images        where each rendering was written
     */
    record Result(boolean passed, String detail, String preferredMode, List<String> modes,
                  boolean identical, List<String> failures, List<String> images) {

        static Result failure(String detail) {
            return new Result(false, detail, null, List.of(), false,
                    List.of(detail), List.of());
        }
    }

    static Result run(VulkanContext context, Path output) {
        if (context == null || context.selectedDevice() == null) {
            return Result.failure("No Vulkan device, so nothing can be rendered.");
        }

        boolean dynamicAvailable =
                RenderTarget.supportsDynamicRendering(context.selectedDevice());
        // What production code would pick here, honouring the override. Both
        // paths are then run regardless, so the one not chosen stays tested.
        RenderTarget.Mode preferred = RenderTarget.chooseMode(context.selectedDevice());
        LOGGER.info("Dynamic rendering is {} on this device; {} would be used",
                dynamicAvailable ? "available" : "unavailable", preferred);

        // The render pass path runs everywhere. The dynamic one runs when the
        // device offers it, and its image must match.
        List<RenderTarget.Mode> modes = new ArrayList<>();
        modes.add(RenderTarget.Mode.RENDER_PASS);
        if (dynamicAvailable) {
            modes.add(RenderTarget.Mode.DYNAMIC_RENDERING);
        }

        List<String> failures = new ArrayList<>();
        List<String> written = new ArrayList<>();
        SceneRenderer.Image first = null;
        boolean identical = true;

        for (RenderTarget.Mode mode : modes) {
            SceneRenderer.Image image = SceneRenderer.render(context, mode);
            if (image == null) {
                failures.add(mode + ": rendering failed; see the log");
                continue;
            }

            Path file = output.resolve("scene-" + mode.name().toLowerCase() + ".png");
            if (writePng(file, image)) {
                written.add(file.toAbsolutePath().toString());
            }

            failures.addAll(check(image, mode));

            if (first == null) {
                first = image;
            } else if (!java.util.Arrays.equals(first.rgba(), image.rgba())) {
                identical = false;
                failures.add("the two rendering paths produced different images");
            }
        }

        if (!failures.isEmpty()) {
            return new Result(false,
                    failures.size() + " graphics failure(s): " + failures.get(0),
                    preferred.name(), modes.stream().map(Enum::name).toList(),
                    identical, failures, written);
        }

        String comparison = modes.size() > 1
                ? " Both rendering paths produced identical images."
                : " Only the render pass path was available.";
        return new Result(true,
                TestScene.expectations().size() + " pixel expectation(s) held across "
                        + modes.size() + " rendering path(s)." + comparison
                        + " Production would use " + preferred + ".",
                preferred.name(), modes.stream().map(Enum::name).toList(),
                identical, List.of(), written);
    }

    /** Compare the rendered image against what the scene says it should be. */
    private static List<String> check(SceneRenderer.Image image, RenderTarget.Mode mode) {
        List<String> failures = new ArrayList<>();

        for (TestScene.Expectation expected : TestScene.expectations()) {
            int[] actual = image.pixel(expected.x(), expected.y());
            if (actual[0] != expected.red()
                    || actual[1] != expected.green()
                    || actual[2] != expected.blue()) {
                failures.add(mode + " at (" + expected.x() + "," + expected.y() + "): expected "
                        + expected.red() + "," + expected.green() + "," + expected.blue()
                        + " but got " + actual[0] + "," + actual[1] + "," + actual[2]
                        + " -- " + expected.reason());
            }
        }

        return failures;
    }

    /**
     * Write the image as a PNG.
     *
     * <p>Hand-rolled rather than pulled from a library, for the same reason
     * {@code tools/compare.py} decodes PNG itself: this runs on a bare JVM with
     * only the Vulkan bindings on the classpath, and an image encoder is not
     * worth a dependency when it is thirty lines.
     */
    private static boolean writePng(Path file, SceneRenderer.Image image) {
        try {
            byte[] raw = new byte[(image.width() * 4 + 1) * image.height()];
            int offset = 0;
            for (int y = 0; y < image.height(); y++) {
                raw[offset++] = 0;   // filter: none
                System.arraycopy(image.rgba(), y * image.width() * 4,
                        raw, offset, image.width() * 4);
                offset += image.width() * 4;
            }

            byte[] header = new byte[13];
            writeInt(header, 0, image.width());
            writeInt(header, 4, image.height());
            header[8] = 8;    // bit depth
            header[9] = 6;    // colour type: RGBA
            header[10] = 0;   // deflate
            header[11] = 0;   // adaptive filtering
            header[12] = 0;   // no interlace

            Files.createDirectories(file.toAbsolutePath().getParent());
            try (var out = Files.newOutputStream(file)) {
                out.write(new byte[]{(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'});
                writeChunk(out, "IHDR", header);
                writeChunk(out, "IDAT", deflate(raw));
                writeChunk(out, "IEND", new byte[0]);
            }
            return true;

        } catch (IOException e) {
            LOGGER.warn("Could not write {}: {}", file, e.toString());
            return false;
        }
    }

    private static byte[] deflate(byte[] data) {
        Deflater deflater = new Deflater(Deflater.BEST_SPEED);
        try {
            deflater.setInput(data);
            deflater.finish();
            byte[] buffer = new byte[data.length + 1024];
            int length = deflater.deflate(buffer);
            byte[] compressed = new byte[length];
            System.arraycopy(buffer, 0, compressed, 0, length);
            return compressed;
        } finally {
            deflater.end();
        }
    }

    private static void writeChunk(java.io.OutputStream out, String type, byte[] body)
            throws IOException {
        byte[] length = new byte[4];
        writeInt(length, 0, body.length);
        out.write(length);

        byte[] typeBytes = type.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        out.write(typeBytes);
        out.write(body);

        CRC32 crc = new CRC32();
        crc.update(typeBytes);
        crc.update(body);
        byte[] checksum = new byte[4];
        writeInt(checksum, 0, (int) crc.getValue());
        out.write(checksum);
    }

    private static void writeInt(byte[] target, int offset, int value) {
        target[offset] = (byte) (value >>> 24);
        target[offset + 1] = (byte) (value >>> 16);
        target[offset + 2] = (byte) (value >>> 8);
        target[offset + 3] = (byte) value;
    }
}
