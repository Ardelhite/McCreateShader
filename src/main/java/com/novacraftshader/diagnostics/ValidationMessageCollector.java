package com.novacraftshader.diagnostics;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.EXTDebugUtils;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkDebugUtilsLabelEXT;
import org.lwjgl.vulkan.VkDebugUtilsMessengerCallbackDataEXT;
import org.lwjgl.vulkan.VkDebugUtilsMessengerCallbackEXT;
import org.lwjgl.vulkan.VkDebugUtilsMessengerCreateInfoEXT;
import org.lwjgl.vulkan.VkDebugUtilsObjectNameInfoEXT;
import org.lwjgl.vulkan.VkInstance;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.StringJoiner;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Receives messages from the Vulkan debug messenger and records them as JSON
 * Lines, per the project plan section 11.5.
 *
 * <p>Structured output is the point. A test run needs to answer "did anything
 * new appear since the last run", which means machine-readable records keyed by
 * message ID rather than lines in the game log.
 *
 * <p>Thread-safe: the layer may call back from any thread that submits Vulkan
 * work.
 */
public final class ValidationMessageCollector implements AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(ValidationMessageCollector.class);
    private static final Gson GSON = new GsonBuilder().serializeNulls().create();

    /** Frame counter and test scene, set by the renderer and TestController. */
    private static final AtomicLong CURRENT_FRAME = new AtomicLong(-1);
    private static final AtomicReference<String> CURRENT_SCENE = new AtomicReference<>();

    private final List<ValidationMessage> messages = Collections.synchronizedList(new ArrayList<>());
    private final Path logFile;

    private VkDebugUtilsMessengerCallbackEXT callback;
    private long messenger = VK10.VK_NULL_HANDLE;

    /**
     * @param logFile where to append JSON Lines, or null to only keep messages
     *                in memory
     */
    public ValidationMessageCollector(Path logFile) {
        this.logFile = logFile;
        if (logFile != null) {
            try {
                Files.createDirectories(logFile.toAbsolutePath().getParent());
                Files.deleteIfExists(logFile);
            } catch (IOException e) {
                LOGGER.warn("Cannot prepare validation log at {}: {}", logFile, e.toString());
            }
        }
    }

    /** Record the frame number messages should be attributed to. */
    public static void setCurrentFrame(long frame) {
        CURRENT_FRAME.set(frame);
    }

    /** Record the test scene messages should be attributed to. */
    public static void setCurrentScene(String scene) {
        CURRENT_SCENE.set(scene);
    }

    /**
     * Fill in a messenger create info on the given stack.
     *
     * <p>Also usable as a {@code pNext} on {@code VkInstanceCreateInfo}, which
     * is the only way to see messages produced by {@code vkCreateInstance}
     * itself -- the ones that explain why instance creation failed.
     */
    public VkDebugUtilsMessengerCreateInfoEXT createInfo(MemoryStack stack) {
        if (callback == null) {
            callback = VkDebugUtilsMessengerCallbackEXT.create(this::onMessage);
        }
        return VkDebugUtilsMessengerCreateInfoEXT.calloc(stack)
                .sType(EXTDebugUtils.VK_STRUCTURE_TYPE_DEBUG_UTILS_MESSENGER_CREATE_INFO_EXT)
                .messageSeverity(
                        EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_SEVERITY_WARNING_BIT_EXT
                                | EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_SEVERITY_ERROR_BIT_EXT)
                .messageType(
                        EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_TYPE_GENERAL_BIT_EXT
                                | EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_TYPE_VALIDATION_BIT_EXT
                                | EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_TYPE_PERFORMANCE_BIT_EXT)
                .pfnUserCallback(callback);
    }

    /**
     * Attach a persistent messenger to an instance.
     *
     * @return true if the messenger was created
     */
    public boolean attach(VkInstance instance) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long[] handle = new long[1];
            int result = EXTDebugUtils.vkCreateDebugUtilsMessengerEXT(
                    instance, createInfo(stack), null, handle);
            if (result != VK10.VK_SUCCESS) {
                LOGGER.warn("vkCreateDebugUtilsMessengerEXT failed with {}", result);
                return false;
            }
            messenger = handle[0];
            return true;
        }
    }

    /** Detach the messenger. Must run before the instance is destroyed. */
    public void detach(VkInstance instance) {
        if (messenger != VK10.VK_NULL_HANDLE) {
            EXTDebugUtils.vkDestroyDebugUtilsMessengerEXT(instance, messenger, null);
            messenger = VK10.VK_NULL_HANDLE;
        }
    }

    /** Every message seen so far. */
    public List<ValidationMessage> messages() {
        synchronized (messages) {
            return List.copyOf(messages);
        }
    }

    /** Messages that would fail a test run. */
    public List<ValidationMessage> failures() {
        return messages().stream().filter(ValidationMessage::isFailure).toList();
    }

    @Override
    public void close() {
        if (callback != null) {
            callback.free();
            callback = null;
        }
    }

    // ---- callback ----

    private int onMessage(int severity, int types, long callbackData, long userData) {
        try {
            VkDebugUtilsMessengerCallbackDataEXT data =
                    VkDebugUtilsMessengerCallbackDataEXT.create(callbackData);

            ValidationMessage record = new ValidationMessage(
                    severityName(severity),
                    typeNames(types),
                    data.pMessageIdNameString(),
                    data.messageIdNumber(),
                    data.pMessageString(),
                    describeObjects(data),
                    CURRENT_FRAME.get(),
                    Thread.currentThread().getName(),
                    CURRENT_SCENE.get());

            messages.add(record);
            append(record);
            log(record);

        } catch (Throwable t) {
            // A throw here would unwind into native code. Swallow and keep the
            // game running; a lost diagnostic is better than a crash.
            LOGGER.error("Validation callback failed", t);
        }
        // False: never abort the call that triggered the message.
        return VK10.VK_FALSE;
    }

    private void append(ValidationMessage record) {
        if (logFile == null) {
            return;
        }
        try (BufferedWriter writer = Files.newBufferedWriter(
                logFile, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
            writer.write(GSON.toJson(record));
            writer.newLine();
        } catch (IOException | UncheckedIOException e) {
            LOGGER.warn("Cannot append to validation log: {}", e.toString());
        }
    }

    private static void log(ValidationMessage record) {
        String id = record.messageId() != null ? record.messageId() : "unnamed";
        if ("ERROR".equals(record.severity())) {
            LOGGER.error("Vulkan validation [{}]: {}", id, record.message());
        } else {
            LOGGER.warn("Vulkan validation [{}]: {}", id, record.message());
        }
    }

    private static String severityName(int severity) {
        if ((severity & EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_SEVERITY_ERROR_BIT_EXT) != 0) {
            return "ERROR";
        }
        if ((severity & EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_SEVERITY_WARNING_BIT_EXT) != 0) {
            return "WARNING";
        }
        if ((severity & EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_SEVERITY_INFO_BIT_EXT) != 0) {
            return "INFO";
        }
        return "VERBOSE";
    }

    private static String typeNames(int types) {
        StringJoiner joiner = new StringJoiner("|");
        if ((types & EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_TYPE_GENERAL_BIT_EXT) != 0) {
            joiner.add("GENERAL");
        }
        if ((types & EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_TYPE_VALIDATION_BIT_EXT) != 0) {
            joiner.add("VALIDATION");
        }
        if ((types & EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_TYPE_PERFORMANCE_BIT_EXT) != 0) {
            joiner.add("PERFORMANCE");
        }
        return joiner.length() == 0 ? "UNKNOWN" : joiner.toString();
    }

    private static String describeObjects(VkDebugUtilsMessengerCallbackDataEXT data) {
        StringJoiner joiner = new StringJoiner(", ");

        VkDebugUtilsObjectNameInfoEXT.Buffer objects = data.pObjects();
        if (objects != null) {
            for (int i = 0; i < data.objectCount(); i++) {
                VkDebugUtilsObjectNameInfoEXT object = objects.get(i);
                String name = object.pObjectNameString();
                joiner.add("type=" + object.objectType()
                        + " handle=0x" + Long.toHexString(object.objectHandle())
                        + (name != null ? " name=" + name : ""));
            }
        }

        VkDebugUtilsLabelEXT.Buffer labels = data.pCmdBufLabels();
        if (labels != null) {
            for (int i = 0; i < data.cmdBufLabelCount(); i++) {
                joiner.add("label=" + labels.get(i).pLabelNameString());
            }
        }

        return joiner.length() == 0 ? "" : joiner.toString();
    }
}
