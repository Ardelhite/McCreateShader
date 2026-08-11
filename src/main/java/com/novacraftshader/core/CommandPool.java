package com.novacraftshader.core;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkCommandBufferAllocateInfo;
import org.lwjgl.vulkan.VkCommandBufferBeginInfo;
import org.lwjgl.vulkan.VkCommandPoolCreateInfo;
import org.lwjgl.vulkan.VkFenceCreateInfo;
import org.lwjgl.vulkan.VkSubmitInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.LongBuffer;
import java.util.function.Consumer;

/**
 * A command pool with fence-backed submission, synchronous or not.
 *
 * <p>Waiting is done on a fence with a timeout rather than
 * {@code vkQueueWaitIdle}. The difference matters: a queue wait blocks on
 * everything the queue is doing, including work this call knows nothing about,
 * and it has no timeout, so a hung GPU hangs Minecraft with no way out. A fence
 * waits for exactly this submission and gives up if the device stops
 * responding, which turns a freeze into a reportable failure.
 *
 * <p>Pool operations are serialized. Vulkan requires a command pool to be
 * externally synchronized, and with asynchronous submission the thread that
 * releases a finished submission is often not the one that made it.
 */
public final class CommandPool implements AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(CommandPool.class);

    /** How long to wait for a submission before treating the device as lost. */
    public static final long DEFAULT_TIMEOUT_NANOS = 5_000_000_000L;

    private final LogicalDevice device;
    private final long handle;

    /** Guards allocation and freeing, which Vulkan requires callers to synchronize. */
    private final Object poolLock = new Object();

    private CommandPool(LogicalDevice device, long handle) {
        this.device = device;
        this.handle = handle;
    }

    /** Create a pool on the device's compute queue family. */
    public static CommandPool create(LogicalDevice device) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkCommandPoolCreateInfo createInfo = VkCommandPoolCreateInfo.calloc(stack)
                    .sType(VK10.VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO)
                    .flags(VK10.VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT)
                    .queueFamilyIndex(device.computeQueueFamily());

            LongBuffer pPool = stack.mallocLong(1);
            int result = VK10.vkCreateCommandPool(device.device(), createInfo, null, pPool);
            if (result != VK10.VK_SUCCESS) {
                LOGGER.error("vkCreateCommandPool failed: {}", VulkanResult.describe(result));
                return null;
            }
            return new CommandPool(device, pPool.get(0));
        }
    }

    public long handle() {
        return handle;
    }

    /**
     * Work in flight on the GPU.
     *
     * <p>Holds the command buffer and fence until the work finishes, because
     * freeing either while the device is still reading them is undefined
     * behaviour rather than a diagnosable error.
     */
    public final class Submission implements AutoCloseable {

        private final VkCommandBuffer commandBuffer;
        private final long fence;
        private boolean released;

        private Submission(VkCommandBuffer commandBuffer, long fence) {
            this.commandBuffer = commandBuffer;
            this.fence = fence;
        }

        /** Whether the GPU has finished, without blocking. */
        public boolean isComplete() {
            if (released) {
                return true;
            }
            return VK10.vkGetFenceStatus(device.device(), fence) == VK10.VK_SUCCESS;
        }

        /**
         * Wait for the work to finish.
         *
         * @param timeoutNanos how long to wait
         * @return null on success, or the reason it did not complete
         */
        public String await(long timeoutNanos) {
            if (released) {
                return null;
            }
            int result = VK10.vkWaitForFences(device.device(), fence, true, timeoutNanos);
            if (result == VK10.VK_TIMEOUT) {
                String reason = "the GPU did not finish within "
                        + (timeoutNanos / 1_000_000) + " ms";
                device.markLost(reason);
                return "Waiting failed: " + reason + ".";
            }
            if (result != VK10.VK_SUCCESS) {
                if (result == VK10.VK_ERROR_DEVICE_LOST) {
                    device.markLost("vkWaitForFences reported the device as lost");
                }
                return "vkWaitForFences failed: " + VulkanResult.describe(result);
            }
            return null;
        }

        /**
         * Release the command buffer and fence.
         *
         * <p>Waits first. Releasing early would hand back objects the device is
         * still using; if the wait times out they are deliberately leaked and
         * left to device destruction, which is the lesser harm.
         */
        @Override
        public void close() {
            if (released) {
                return;
            }
            released = true;

            String failure = await(DEFAULT_TIMEOUT_NANOS);
            if (failure != null) {
                LOGGER.error("Not releasing a command buffer still in use: {}", failure);
                return;
            }

            synchronized (poolLock) {
                VK10.vkDestroyFence(device.device(), fence, null);
                VK10.vkFreeCommandBuffers(device.device(), handle, commandBuffer);
            }
        }
    }

    /**
     * Record and submit one command buffer without waiting for it.
     *
     * <p>The caller owns the returned submission and must close it, which is
     * what frees the command buffer and fence.
     *
     * @param recorder records into the buffer between begin and end
     * @return the submission, or null if it could not be started
     */
    public Submission submitAsync(Consumer<VkCommandBuffer> recorder) {
        return submitAsync(recorder, VK10.VK_NULL_HANDLE, VK10.VK_NULL_HANDLE);
    }

    /**
     * Record and submit without waiting, optionally synchronizing with
     * semaphores.
     *
     * @param waitOn semaphore to wait on before the work starts, or NULL
     * @param signal semaphore to signal when it finishes, or NULL
     */
    public Submission submitAsync(Consumer<VkCommandBuffer> recorder,
                                  long waitOn, long signal) {
        VkCommandBuffer commandBuffer;
        long fence;

        synchronized (poolLock) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkCommandBufferAllocateInfo allocateInfo =
                        VkCommandBufferAllocateInfo.calloc(stack)
                                .sType(VK10.VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO)
                                .commandPool(handle)
                                .level(VK10.VK_COMMAND_BUFFER_LEVEL_PRIMARY)
                                .commandBufferCount(1);

                PointerBuffer pBuffer = stack.mallocPointer(1);
                int result = VK10.vkAllocateCommandBuffers(
                        device.device(), allocateInfo, pBuffer);
                if (result != VK10.VK_SUCCESS) {
                    LOGGER.error("vkAllocateCommandBuffers failed: {}",
                            VulkanResult.describe(result));
                    return null;
                }
                commandBuffer = new VkCommandBuffer(pBuffer.get(0), device.device());

                VkFenceCreateInfo fenceInfo = VkFenceCreateInfo.calloc(stack)
                        .sType(VK10.VK_STRUCTURE_TYPE_FENCE_CREATE_INFO);
                LongBuffer pFence = stack.mallocLong(1);
                result = VK10.vkCreateFence(device.device(), fenceInfo, null, pFence);
                if (result != VK10.VK_SUCCESS) {
                    VK10.vkFreeCommandBuffers(device.device(), handle, commandBuffer);
                    LOGGER.error("vkCreateFence failed: {}", VulkanResult.describe(result));
                    return null;
                }
                fence = pFence.get(0);
            }
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkCommandBufferBeginInfo beginInfo = VkCommandBufferBeginInfo.calloc(stack)
                    .sType(VK10.VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO)
                    .flags(VK10.VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT);

            int result = VK10.vkBeginCommandBuffer(commandBuffer, beginInfo);
            if (result != VK10.VK_SUCCESS) {
                discard(commandBuffer, fence);
                LOGGER.error("vkBeginCommandBuffer failed: {}", VulkanResult.describe(result));
                return null;
            }

            recorder.accept(commandBuffer);

            result = VK10.vkEndCommandBuffer(commandBuffer);
            if (result != VK10.VK_SUCCESS) {
                discard(commandBuffer, fence);
                LOGGER.error("vkEndCommandBuffer failed: {}", VulkanResult.describe(result));
                return null;
            }

            VkSubmitInfo submitInfo = VkSubmitInfo.calloc(stack)
                    .sType(VK10.VK_STRUCTURE_TYPE_SUBMIT_INFO)
                    .pCommandBuffers(stack.pointers(commandBuffer));

            if (waitOn != VK10.VK_NULL_HANDLE) {
                // The stage that waits, not the whole submission: the image is
                // only needed once something writes colour to it.
                submitInfo.waitSemaphoreCount(1)
                        .pWaitSemaphores(stack.longs(waitOn))
                        .pWaitDstStageMask(stack.ints(
                                VK10.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT
                                        | VK10.VK_PIPELINE_STAGE_TRANSFER_BIT));
            }
            if (signal != VK10.VK_NULL_HANDLE) {
                submitInfo.pSignalSemaphores(stack.longs(signal));
            }

            result = device.submitToComputeQueue(submitInfo, fence);
            if (result != VK10.VK_SUCCESS) {
                discard(commandBuffer, fence);
                LOGGER.error("vkQueueSubmit failed: {}", VulkanResult.describe(result));
                return null;
            }

            return new Submission(commandBuffer, fence);

        } catch (Throwable t) {
            discard(commandBuffer, fence);
            LOGGER.error("Command recording threw", t);
            return null;
        }
    }

    /**
     * Record and submit, waiting on one semaphore and signalling another.
     *
     * <p>What presentation needs: the work must not start until the swapchain
     * image is available, and the present must not start until the work is
     * done. Doing that with fences instead would serialize the whole pipeline
     * against the host.
     *
     * <p>Waits for completion before returning, so the caller may present
     * immediately afterwards.
     *
     * @param recorder  records into the buffer between begin and end
     * @param waitOn    semaphore to wait on, or VK_NULL_HANDLE
     * @param signal    semaphore to signal, or VK_NULL_HANDLE
     * @return null on success, or the reason it failed
     */
    public String submitAndSignal(Consumer<VkCommandBuffer> recorder,
                                  long waitOn, long signal) {
        Submission submission = submitAsync(recorder, waitOn, signal);
        if (submission == null) {
            return "The work could not be submitted; see the log for the Vulkan error.";
        }
        String failure = submission.await(DEFAULT_TIMEOUT_NANOS);
        submission.close();
        return failure;
    }

    /**
     * Record, submit and wait.
     *
     * @param recorder     records into the buffer between begin and end
     * @param timeoutNanos how long to wait before giving up
     * @return null on success, or the reason it failed
     */
    public String submit(Consumer<VkCommandBuffer> recorder, long timeoutNanos) {
        Submission submission = submitAsync(recorder);
        if (submission == null) {
            return "The work could not be submitted; see the log for the Vulkan error.";
        }
        String failure = submission.await(timeoutNanos);
        submission.close();
        return failure;
    }

    /** Record, submit and wait with the default timeout. */
    public String submit(Consumer<VkCommandBuffer> recorder) {
        return submit(recorder, DEFAULT_TIMEOUT_NANOS);
    }

    @Override
    public void close() {
        if (handle != VK10.VK_NULL_HANDLE) {
            // Destroying the pool frees every command buffer allocated from it,
            // so anything still outstanding goes with it.
            synchronized (poolLock) {
                VK10.vkDestroyCommandPool(device.device(), handle, null);
            }
        }
    }

    /** Release objects for work that was never submitted. */
    private void discard(VkCommandBuffer commandBuffer, long fence) {
        synchronized (poolLock) {
            VK10.vkDestroyFence(device.device(), fence, null);
            VK10.vkFreeCommandBuffers(device.device(), handle, commandBuffer);
        }
    }
}
