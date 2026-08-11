package com.novacraftshader.graphics;

import com.novacraftshader.core.CommandPool;
import com.novacraftshader.core.DeviceMemory;
import com.novacraftshader.core.GpuBuffer;
import com.novacraftshader.core.GpuImage;
import com.novacraftshader.core.GraphicsPipeline;
import com.novacraftshader.core.LogicalDevice;
import com.novacraftshader.core.RenderTarget;
import com.novacraftshader.core.ShaderCompiler;
import com.novacraftshader.core.VulkanContext;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/**
 * Draws {@link TestScene} into an image and reads the pixels back.
 *
 * <p>Offscreen rather than to a window, because that is what makes the result
 * checkable. There is no swapchain, no presentation and no display, so it runs
 * on a headless CI machine against a software implementation and produces
 * exactly the same pixels as a real GPU would.
 *
 * <p>Presentation is a separate concern with its own failure modes, and one
 * that cannot be verified without a screen. Getting the drawing right first
 * means that when a window is added, anything wrong with it is about the window.
 */
public final class SceneRenderer {

    private static final Logger LOGGER = LoggerFactory.getLogger(SceneRenderer.class);

    private static final String VERTEX_SHADER = """
            #version 450

            layout(location = 0) in vec3 inPosition;
            layout(location = 1) in vec3 inColor;

            layout(location = 0) out vec3 fragColor;

            void main() {
                gl_Position = vec4(inPosition, 1.0);
                fragColor = inColor;
            }
            """;

    private static final String FRAGMENT_SHADER = """
            #version 450

            layout(location = 0) in vec3 fragColor;
            layout(location = 0) out vec4 outColor;

            void main() {
                outColor = vec4(fragColor, 1.0);
            }
            """;

    /** Colour format. Eight bits a channel, so a pixel is an exact byte triple. */
    private static final int COLOR_FORMAT = VK10.VK_FORMAT_R8G8B8A8_UNORM;

    private SceneRenderer() {}

    /**
     * A rendered image.
     *
     * @param width  pixels across
     * @param height pixels down
     * @param rgba   tightly packed RGBA bytes, top row first
     * @param mode   how it was rendered
     */
    public record Image(int width, int height, byte[] rgba, RenderTarget.Mode mode) {

        /** The red, green and blue at a pixel. */
        public int[] pixel(int x, int y) {
            int offset = (y * width + x) * 4;
            return new int[]{
                    rgba[offset] & 0xFF,
                    rgba[offset + 1] & 0xFF,
                    rgba[offset + 2] & 0xFF};
        }
    }

    /**
     * Render the test scene.
     *
     * @param context the Vulkan context to draw with
     * @param mode    which rendering path to take
     * @return the image, or null on failure; the reason is logged
     */
    public static Image render(VulkanContext context, RenderTarget.Mode mode) {
        return render(context, mode, TestScene.WIDTH, TestScene.HEIGHT);
    }

    /**
     * Render the test scene at a given size.
     *
     * <p>The geometry is in clip space, so it fills whatever size is asked for.
     * Useful for measuring what the bridge costs at a resolution a real frame
     * would use, where the readback dominates.
     *
     * @param width  pixels across
     * @param height pixels down
     */
    public static Image render(VulkanContext context, RenderTarget.Mode mode,
                               int width, int height) {
        LogicalDevice device = context.computeDevice();
        if (device == null || !device.isUsable()) {
            LOGGER.error("No usable device to render with");
            return null;
        }

        int depthFormat = GpuImage.chooseDepthFormat(context.selectedHandle());
        if (depthFormat == VK10.VK_FORMAT_UNDEFINED) {
            LOGGER.error("This device offers no usable depth attachment format");
            return null;
        }
        if (!GpuImage.supportsColorAttachmentAndTransfer(
                context.selectedHandle(), COLOR_FORMAT)) {
            LOGGER.error("R8G8B8A8_UNORM cannot be a colour attachment and copied from here");
            return null;
        }

        List<AutoCloseable> resources = new ArrayList<>();
        DeviceMemory allocator = new DeviceMemory(device);
        // First in, so closeAll -- which runs in reverse -- closes it last.
        //
        // Not try-with-resources: that closes the allocator before the enclosing
        // finally block runs, which means before the buffers it allocated for.
        // The allocator then reported every one of them as leaked and freed them
        // itself, and closeAll freed them a second time afterwards. Ownership
        // has to be released inside out, and one list is the only way to say so.
        resources.add(allocator);

        try {
            ShaderCompiler compiler = context.shaderCompiler();
            if (compiler == null) {
                LOGGER.error("The shader compiler is unavailable");
                return null;
            }

            long vertexModule = compileModule(compiler, device, VERTEX_SHADER,
                    Shaderc.shaderc_vertex_shader, "scene.vert");
            long fragmentModule = compileModule(compiler, device, FRAGMENT_SHADER,
                    Shaderc.shaderc_fragment_shader, "scene.frag");
            if (vertexModule == VK10.VK_NULL_HANDLE
                    || fragmentModule == VK10.VK_NULL_HANDLE) {
                return null;
            }

            RenderTarget target = RenderTarget.create(device, allocator,
                    width, height, COLOR_FORMAT, depthFormat,
                    mode, TestScene.CLEAR_COLOR);
            if (target == null) {
                return null;
            }
            resources.add(target);

            GraphicsPipeline pipeline = GraphicsPipeline.create(device, target,
                    vertexModule, fragmentModule, context.pipelineCacheHandle());
            if (pipeline == null) {
                return null;
            }
            resources.add(pipeline);

            CommandPool commands = CommandPool.create(device);
            if (commands == null) {
                LOGGER.error("Could not create a command pool");
                return null;
            }
            resources.add(commands);

            float[] vertexData = TestScene.vertices();
            GpuBuffer vertices = uploadVertices(device, allocator, commands,
                    vertexData, resources);
            if (vertices == null) {
                return null;
            }

            long imageBytes = (long) width * height * 4;
            GpuBuffer readback = GpuBuffer.create(device, allocator, imageBytes,
                    VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT, DeviceMemory.Use.HOST_READBACK);
            if (readback == null) {
                LOGGER.error("Could not allocate a readback buffer");
                return null;
            }
            resources.add(readback);

            int vertexCount = vertexData.length / 6;
            String failure = commands.submit(commandBuffer -> {
                target.begin(commandBuffer);
                pipeline.draw(commandBuffer, vertices, vertexCount);
                target.end(commandBuffer);

                // The render pass leaves the colour image ready to be copied
                // from; dynamic rendering does not, so it is moved here.
                target.color().transition(commandBuffer,
                        VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                        VK10.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT,
                        VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                        VK10.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT,
                        VK10.VK_ACCESS_TRANSFER_READ_BIT);

                copyToBuffer(commandBuffer, target.color(), readback);
            });

            if (failure != null) {
                LOGGER.error("Rendering failed: {}", failure);
                return null;
            }

            ByteBuffer pixels = MemoryUtil.memAlloc((int) imageBytes)
                    .order(ByteOrder.nativeOrder());
            try {
                String readFailure = readback.read(pixels);
                if (readFailure != null) {
                    LOGGER.error("Readback failed: {}", readFailure);
                    return null;
                }
                pixels.rewind();
                byte[] rgba = new byte[(int) imageBytes];
                pixels.get(rgba);
                return new Image(width, height, rgba, mode);
            } finally {
                MemoryUtil.memFree(pixels);
            }

        } catch (Throwable t) {
            LOGGER.error("Scene rendering threw", t);
            return null;
        } finally {
            closeAll(resources);
        }
    }

    /**
     * Compile this scene's vertex shader into a module the caller owns.
     *
     * <p>For callers that keep a pipeline alive across frames instead of the
     * one-shot render above. {@link com.novacraftshader.core.GraphicsPipeline}
     * takes ownership of the module on creation either way.
     *
     * @return the module, or VK_NULL_HANDLE on failure; the reason is logged
     */
    public static long compileVertexShader(VulkanContext context, LogicalDevice device) {
        ShaderCompiler compiler = context.shaderCompiler();
        if (compiler == null) {
            LOGGER.error("The shader compiler is unavailable");
            return VK10.VK_NULL_HANDLE;
        }
        return compileModule(compiler, device, VERTEX_SHADER,
                Shaderc.shaderc_vertex_shader, "scene.vert");
    }

    /** The fragment-shader counterpart of {@link #compileVertexShader}. */
    public static long compileFragmentShader(VulkanContext context, LogicalDevice device) {
        ShaderCompiler compiler = context.shaderCompiler();
        if (compiler == null) {
            LOGGER.error("The shader compiler is unavailable");
            return VK10.VK_NULL_HANDLE;
        }
        return compileModule(compiler, device, FRAGMENT_SHADER,
                Shaderc.shaderc_fragment_shader, "scene.frag");
    }

    // ---- helpers ----

    private static long compileModule(ShaderCompiler compiler, LogicalDevice device,
                                      String source, int kind, String name) {
        ShaderCompiler.Result compiled = compiler.compile(source, kind, name, "main");
        if (!compiled.isSuccess()) {
            LOGGER.error("{} did not compile: {}", name, compiled.error());
            return VK10.VK_NULL_HANDLE;
        }
        return compiler.createModule(device, compiled.spirv());
    }

    private static GpuBuffer uploadVertices(LogicalDevice device, DeviceMemory allocator,
                                            CommandPool commands, float[] data,
                                            List<AutoCloseable> resources) {
        long bytes = (long) data.length * Float.BYTES;

        GpuBuffer vertices = GpuBuffer.create(device, allocator, bytes,
                VK10.VK_BUFFER_USAGE_VERTEX_BUFFER_BIT
                        | VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT,
                DeviceMemory.Use.DEVICE_LOCAL);
        if (vertices == null) {
            LOGGER.error("Could not allocate a vertex buffer");
            return null;
        }
        resources.add(vertices);

        try (GpuBuffer staging = GpuBuffer.create(device, allocator, bytes,
                VK10.VK_BUFFER_USAGE_TRANSFER_SRC_BIT, DeviceMemory.Use.HOST_UPLOAD)) {
            if (staging == null) {
                LOGGER.error("Could not allocate a staging buffer for vertices");
                return null;
            }

            ByteBuffer source = MemoryUtil.memAlloc((int) bytes).order(ByteOrder.nativeOrder());
            try {
                source.asFloatBuffer().put(data);
                String failure = staging.write(source);
                if (failure != null) {
                    LOGGER.error("Vertex staging write failed: {}", failure);
                    return null;
                }
            } finally {
                MemoryUtil.memFree(source);
            }

            String failure = commands.submit(commandBuffer -> {
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    var region = org.lwjgl.vulkan.VkBufferCopy.calloc(1, stack);
                    region.get(0).srcOffset(0).dstOffset(0).size(bytes);
                    VK10.vkCmdCopyBuffer(commandBuffer, staging.handle(),
                            vertices.handle(), region);
                }
            });
            if (failure != null) {
                LOGGER.error("Vertex upload failed: {}", failure);
                return null;
            }
        }

        return vertices;
    }

    private static void copyToBuffer(org.lwjgl.vulkan.VkCommandBuffer commandBuffer,
                                     GpuImage image, GpuBuffer destination) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferImageCopy.Buffer region = VkBufferImageCopy.calloc(1, stack);
            region.get(0)
                    .bufferOffset(0)
                    // Zero means tightly packed, which is what the readback
                    // expects when it indexes pixels by row.
                    .bufferRowLength(0)
                    .bufferImageHeight(0);
            region.get(0).imageSubresource()
                    .aspectMask(image.aspect())
                    .mipLevel(0)
                    .baseArrayLayer(0)
                    .layerCount(1);
            region.get(0).imageOffset().set(0, 0, 0);
            region.get(0).imageExtent().set(image.width(), image.height(), 1);

            VK10.vkCmdCopyImageToBuffer(commandBuffer, image.handle(),
                    VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, destination.handle(), region);
        }
    }

    private static void closeAll(List<AutoCloseable> resources) {
        for (int i = resources.size() - 1; i >= 0; i--) {
            try {
                resources.get(i).close();
            } catch (Exception e) {
                LOGGER.warn("Failed to close {}: {}",
                        resources.get(i).getClass().getSimpleName(), e.toString());
            }
        }
    }
}
