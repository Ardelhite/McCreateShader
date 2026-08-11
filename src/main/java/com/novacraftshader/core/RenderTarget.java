package com.novacraftshader.core;

import com.novacraftshader.DevMode;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRDynamicRendering;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK13;
import org.lwjgl.vulkan.VkAttachmentDescription;
import org.lwjgl.vulkan.VkAttachmentReference;
import org.lwjgl.vulkan.VkClearValue;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkFramebufferCreateInfo;
import org.lwjgl.vulkan.VkRenderPassBeginInfo;
import org.lwjgl.vulkan.VkRenderPassCreateInfo;
import org.lwjgl.vulkan.VkRenderingAttachmentInfo;
import org.lwjgl.vulkan.VkRenderingInfo;
import org.lwjgl.vulkan.VkSubpassDependency;
import org.lwjgl.vulkan.VkSubpassDescription;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.LongBuffer;

/**
 * Somewhere to draw: a colour attachment, a depth attachment, and whatever
 * Vulkan needs to render into them.
 *
 * <p>Two ways to do that, chosen by capability rather than by version number:
 *
 * <ul>
 *   <li><b>Dynamic rendering</b> ({@code VK_KHR_dynamic_rendering}, core in
 *       Vulkan 1.3). Attachments are named at record time; there is no render
 *       pass or framebuffer object at all.</li>
 *   <li><b>Render pass</b>, the original scheme. Attachments, their load and
 *       store behaviour and their layout transitions are baked into an object
 *       up front.</li>
 * </ul>
 *
 * <p>Both are implemented because the extension is not universal, and both are
 * kept exercised: {@code -Dnovacraftshader.graphics.forceRenderPass=true} takes
 * the older path on a device that supports the newer one. Without that switch
 * the fallback would be dead code on every machine available to test on, which
 * is exactly how a fallback comes to be broken when it is finally needed.
 */
public final class RenderTarget implements AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(RenderTarget.class);

    /** How rendering is set up. */
    public enum Mode {
        /** Attachments named at record time. Needs dynamic rendering. */
        DYNAMIC_RENDERING,
        /** Attachments baked into a render pass and framebuffer. Always available. */
        RENDER_PASS
    }

    private final LogicalDevice device;
    private final Mode mode;
    private final GpuImage color;
    private final GpuImage depth;
    private final long renderPass;
    private final long framebuffer;
    private final float[] clearColor;

    /**
     * Whether to call the core entry points rather than the KHR ones.
     *
     * <p>Dynamic rendering was promoted into Vulkan 1.3, and the two names are
     * not interchangeable: the KHR alias only exists when the extension is
     * enabled, and the extension is only enabled on a device older than 1.3.
     * Calling the wrong one is a null function pointer, which arrives as a
     * NullPointerException from inside command recording with nothing to say
     * why. Asked of the device rather than inferred from a version number.
     */
    private final boolean coreDynamicRendering;

    private RenderTarget(LogicalDevice device, Mode mode, GpuImage color, GpuImage depth,
                         long renderPass, long framebuffer, float[] clearColor) {
        this.device = device;
        this.mode = mode;
        this.color = color;
        this.depth = depth;
        this.renderPass = renderPass;
        this.framebuffer = framebuffer;
        this.clearColor = clearColor.clone();
        this.coreDynamicRendering =
                device.device().getCapabilities().vkCmdBeginRendering != VK10.VK_NULL_HANDLE;
    }

    /**
     * Whether this device can render without a render pass object.
     *
     * <p>The device extension is checked rather than the API version, because a
     * 1.2 implementation may expose it and a 1.3 one has it in core.
     */
    public static boolean supportsDynamicRendering(PhysicalDeviceInfo info) {
        return info.apiVersion().isAtLeast(1, 3)
                || info.hasExtension(KHRDynamicRendering.VK_KHR_DYNAMIC_RENDERING_EXTENSION_NAME);
    }

    /** Which mode will be used on this device, taking the override into account. */
    public static Mode chooseMode(PhysicalDeviceInfo info) {
        if (DevMode.isRenderPassForced()) {
            return Mode.RENDER_PASS;
        }
        return supportsDynamicRendering(info) ? Mode.DYNAMIC_RENDERING : Mode.RENDER_PASS;
    }

    /**
     * Create a target of the given size.
     *
     * @param colorFormat colour attachment format
     * @param depthFormat depth attachment format
     * @param clearColor  four components, 0..1
     * @return the target, or null if it could not be created
     */
    public static RenderTarget create(LogicalDevice device, DeviceMemory allocator,
                                      int width, int height,
                                      int colorFormat, int depthFormat,
                                      Mode mode, float[] clearColor) {
        GpuImage color = GpuImage.create(device, allocator, width, height, colorFormat,
                VK10.VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT
                        | VK10.VK_IMAGE_USAGE_TRANSFER_SRC_BIT);
        if (color == null) {
            return null;
        }

        GpuImage depth = GpuImage.create(device, allocator, width, height, depthFormat,
                VK10.VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT);
        if (depth == null) {
            color.close();
            return null;
        }

        if (mode == Mode.DYNAMIC_RENDERING) {
            return new RenderTarget(device, mode, color, depth,
                    VK10.VK_NULL_HANDLE, VK10.VK_NULL_HANDLE, clearColor);
        }

        long renderPass = createRenderPass(device, colorFormat, depthFormat);
        if (renderPass == VK10.VK_NULL_HANDLE) {
            depth.close();
            color.close();
            return null;
        }

        long framebuffer = createFramebuffer(device, renderPass, color, depth, width, height);
        if (framebuffer == VK10.VK_NULL_HANDLE) {
            VK10.vkDestroyRenderPass(device.device(), renderPass, null);
            depth.close();
            color.close();
            return null;
        }

        return new RenderTarget(device, mode, color, depth, renderPass, framebuffer, clearColor);
    }

    public Mode mode() {
        return mode;
    }

    public GpuImage color() {
        return color;
    }

    public GpuImage depth() {
        return depth;
    }

    /** The render pass a pipeline must be built against, or NULL for dynamic rendering. */
    public long renderPass() {
        return renderPass;
    }

    public int width() {
        return color.width();
    }

    public int height() {
        return color.height();
    }

    /**
     * Begin rendering, clearing both attachments.
     *
     * <p>With a render pass the layout transitions are part of the pass. With
     * dynamic rendering they are not, so they are recorded here — the same
     * work either way, just stated in a different place.
     */
    public void begin(VkCommandBuffer commandBuffer) {
        if (mode == Mode.RENDER_PASS) {
            beginRenderPass(commandBuffer);
            // The pass performs these transitions itself. Only the bookkeeping
            // is updated; recording a barrier here would be illegal inside a
            // subpass with no self-dependency.
            color.assumeLayout(VK10.VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
            depth.assumeLayout(VK10.VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);
            return;
        }
        beginDynamicRendering(commandBuffer);
    }

    /** End rendering. */
    public void end(VkCommandBuffer commandBuffer) {
        if (mode == Mode.RENDER_PASS) {
            VK10.vkCmdEndRenderPass(commandBuffer);
            // The pass declares TRANSFER_SRC_OPTIMAL as the colour attachment's
            // final layout, and its subpass dependency covers the wait. A caller
            // asking for that layout afterwards therefore gets a no-op.
            color.assumeLayout(VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
        } else if (coreDynamicRendering) {
            VK13.vkCmdEndRendering(commandBuffer);
        } else {
            KHRDynamicRendering.vkCmdEndRenderingKHR(commandBuffer);
        }
    }

    @Override
    public void close() {
        if (framebuffer != VK10.VK_NULL_HANDLE) {
            VK10.vkDestroyFramebuffer(device.device(), framebuffer, null);
        }
        if (renderPass != VK10.VK_NULL_HANDLE) {
            VK10.vkDestroyRenderPass(device.device(), renderPass, null);
        }
        depth.close();
        color.close();
    }

    // ---- dynamic rendering ----

    private void beginDynamicRendering(VkCommandBuffer commandBuffer) {
        // Not part of a render pass, so the transitions are ours to record.
        color.transition(commandBuffer, VK10.VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,
                VK10.VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
                VK10.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT,
                0, VK10.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT);
        depth.transition(commandBuffer, VK10.VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL,
                VK10.VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
                VK10.VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT,
                0, VK10.VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT);

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkRenderingAttachmentInfo.Buffer colorAttachment =
                    VkRenderingAttachmentInfo.calloc(1, stack);
            colorAttachment.get(0)
                    .sType(VK13.VK_STRUCTURE_TYPE_RENDERING_ATTACHMENT_INFO)
                    .imageView(color.view())
                    .imageLayout(VK10.VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL)
                    .loadOp(VK10.VK_ATTACHMENT_LOAD_OP_CLEAR)
                    .storeOp(VK10.VK_ATTACHMENT_STORE_OP_STORE);
            colorAttachment.get(0).clearValue().color()
                    .float32(0, clearColor[0])
                    .float32(1, clearColor[1])
                    .float32(2, clearColor[2])
                    .float32(3, clearColor[3]);

            VkRenderingAttachmentInfo depthAttachment =
                    VkRenderingAttachmentInfo.calloc(stack)
                            .sType(VK13.VK_STRUCTURE_TYPE_RENDERING_ATTACHMENT_INFO)
                            .imageView(depth.view())
                            .imageLayout(VK10.VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL)
                            .loadOp(VK10.VK_ATTACHMENT_LOAD_OP_CLEAR)
                            .storeOp(VK10.VK_ATTACHMENT_STORE_OP_DONT_CARE);
            depthAttachment.clearValue().depthStencil().depth(1.0f).stencil(0);

            VkRenderingInfo renderingInfo = VkRenderingInfo.calloc(stack)
                    .sType(VK13.VK_STRUCTURE_TYPE_RENDERING_INFO)
                    .layerCount(1)
                    .pColorAttachments(colorAttachment)
                    .pDepthAttachment(depthAttachment);
            renderingInfo.renderArea().offset().set(0, 0);
            renderingInfo.renderArea().extent().set(width(), height());

            if (coreDynamicRendering) {
                VK13.vkCmdBeginRendering(commandBuffer, renderingInfo);
            } else {
                KHRDynamicRendering.vkCmdBeginRenderingKHR(commandBuffer, renderingInfo);
            }
        }
    }

    // ---- render pass ----

    private void beginRenderPass(VkCommandBuffer commandBuffer) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkClearValue.Buffer clears = VkClearValue.calloc(2, stack);
            clears.get(0).color()
                    .float32(0, clearColor[0])
                    .float32(1, clearColor[1])
                    .float32(2, clearColor[2])
                    .float32(3, clearColor[3]);
            clears.get(1).depthStencil().depth(1.0f).stencil(0);

            VkRenderPassBeginInfo beginInfo = VkRenderPassBeginInfo.calloc(stack)
                    .sType(VK10.VK_STRUCTURE_TYPE_RENDER_PASS_BEGIN_INFO)
                    .renderPass(renderPass)
                    .framebuffer(framebuffer)
                    .pClearValues(clears);
            beginInfo.renderArea().offset().set(0, 0);
            beginInfo.renderArea().extent().set(width(), height());

            VK10.vkCmdBeginRenderPass(commandBuffer, beginInfo,
                    VK10.VK_SUBPASS_CONTENTS_INLINE);
        }
    }

    private static long createRenderPass(LogicalDevice device, int colorFormat, int depthFormat) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkAttachmentDescription.Buffer attachments =
                    VkAttachmentDescription.calloc(2, stack);

            attachments.get(0)
                    .format(colorFormat)
                    .samples(VK10.VK_SAMPLE_COUNT_1_BIT)
                    .loadOp(VK10.VK_ATTACHMENT_LOAD_OP_CLEAR)
                    .storeOp(VK10.VK_ATTACHMENT_STORE_OP_STORE)
                    .stencilLoadOp(VK10.VK_ATTACHMENT_LOAD_OP_DONT_CARE)
                    .stencilStoreOp(VK10.VK_ATTACHMENT_STORE_OP_DONT_CARE)
                    .initialLayout(VK10.VK_IMAGE_LAYOUT_UNDEFINED)
                    // Ends where the readback copy wants it, so no separate
                    // transition is needed afterwards.
                    .finalLayout(VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);

            attachments.get(1)
                    .format(depthFormat)
                    .samples(VK10.VK_SAMPLE_COUNT_1_BIT)
                    .loadOp(VK10.VK_ATTACHMENT_LOAD_OP_CLEAR)
                    .storeOp(VK10.VK_ATTACHMENT_STORE_OP_DONT_CARE)
                    .stencilLoadOp(VK10.VK_ATTACHMENT_LOAD_OP_DONT_CARE)
                    .stencilStoreOp(VK10.VK_ATTACHMENT_STORE_OP_DONT_CARE)
                    .initialLayout(VK10.VK_IMAGE_LAYOUT_UNDEFINED)
                    .finalLayout(VK10.VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);

            VkAttachmentReference.Buffer colorReference = VkAttachmentReference.calloc(1, stack);
            colorReference.get(0)
                    .attachment(0)
                    .layout(VK10.VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);

            VkAttachmentReference depthReference = VkAttachmentReference.calloc(stack)
                    .attachment(1)
                    .layout(VK10.VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);

            VkSubpassDescription.Buffer subpass = VkSubpassDescription.calloc(1, stack);
            subpass.get(0)
                    .pipelineBindPoint(VK10.VK_PIPELINE_BIND_POINT_GRAPHICS)
                    .colorAttachmentCount(1)
                    .pColorAttachments(colorReference)
                    .pDepthStencilAttachment(depthReference);

            // The copy that follows must wait for colour writes to land.
            VkSubpassDependency.Buffer dependency = VkSubpassDependency.calloc(1, stack);
            dependency.get(0)
                    .srcSubpass(0)
                    .dstSubpass(VK10.VK_SUBPASS_EXTERNAL)
                    .srcStageMask(VK10.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT)
                    .dstStageMask(VK10.VK_PIPELINE_STAGE_TRANSFER_BIT)
                    .srcAccessMask(VK10.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT)
                    .dstAccessMask(VK10.VK_ACCESS_TRANSFER_READ_BIT);

            VkRenderPassCreateInfo createInfo = VkRenderPassCreateInfo.calloc(stack)
                    .sType(VK10.VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO)
                    .pAttachments(attachments)
                    .pSubpasses(subpass)
                    .pDependencies(dependency);

            LongBuffer pRenderPass = stack.mallocLong(1);
            int result = VK10.vkCreateRenderPass(device.device(), createInfo, null, pRenderPass);
            if (result != VK10.VK_SUCCESS) {
                LOGGER.error("vkCreateRenderPass failed: {}", VulkanResult.describe(result));
                return VK10.VK_NULL_HANDLE;
            }
            return pRenderPass.get(0);
        }
    }

    private static long createFramebuffer(LogicalDevice device, long renderPass,
                                          GpuImage color, GpuImage depth,
                                          int width, int height) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkFramebufferCreateInfo createInfo = VkFramebufferCreateInfo.calloc(stack)
                    .sType(VK10.VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO)
                    .renderPass(renderPass)
                    .pAttachments(stack.longs(color.view(), depth.view()))
                    .width(width)
                    .height(height)
                    .layers(1);

            LongBuffer pFramebuffer = stack.mallocLong(1);
            int result = VK10.vkCreateFramebuffer(
                    device.device(), createInfo, null, pFramebuffer);
            if (result != VK10.VK_SUCCESS) {
                LOGGER.error("vkCreateFramebuffer failed: {}", VulkanResult.describe(result));
                return VK10.VK_NULL_HANDLE;
            }
            return pFramebuffer.get(0);
        }
    }
}
