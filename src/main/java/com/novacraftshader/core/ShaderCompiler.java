package com.novacraftshader.core;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.shaderc.Shaderc;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * GLSL to SPIR-V, with the compiler kept alive between calls.
 *
 * <p>Two things the previous implementation did not do. The shaderc compiler is
 * created once instead of per shader, and results are cached by a key that
 * includes the target environment as well as the source, so a change to either
 * produces a recompile and an unchanged shader does not.
 *
 * <p>The cache is per session. A disk cache keyed by driver identity belongs
 * with pipeline caching, which is a later phase.
 */
public final class ShaderCompiler implements AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(ShaderCompiler.class);

    private final long compiler;
    private final Map<String, byte[]> cache = new ConcurrentHashMap<>();
    private final int targetEnvVersion;

    private ShaderCompiler(long compiler, int targetEnvVersion) {
        this.compiler = compiler;
        this.targetEnvVersion = targetEnvVersion;
    }

    /**
     * Create a compiler targeting Vulkan 1.0.
     *
     * <p>SPIR-V 1.0 is accepted by every Vulkan version, so targeting the
     * floor means one binary works on the oldest supported driver and on
     * MoltenVK alike. Later phases that need newer SPIR-V features can raise
     * this per shader once the capability check for them exists.
     */
    public static ShaderCompiler create() {
        long handle = Shaderc.shaderc_compiler_initialize();
        if (handle == 0) {
            LOGGER.error("shaderc_compiler_initialize returned null");
            return null;
        }
        return new ShaderCompiler(handle, Shaderc.shaderc_env_version_vulkan_1_0);
    }

    /**
     * The outcome of a compilation.
     *
     * @param spirv    the bytecode, or null on failure
     * @param log      compiler diagnostics, empty when there were none
     * @param cacheKey the key this result is stored under
     * @param cached   whether the result came from the cache
     * @param error    the failure reason, or null on success
     */
    public record Result(byte[] spirv, String log, String cacheKey, boolean cached, String error) {

        public boolean isSuccess() {
            return spirv != null;
        }
    }

    /**
     * Compile GLSL to SPIR-V.
     *
     * @param source     GLSL source
     * @param kind       a {@code Shaderc.shaderc_*_shader} constant
     * @param name       a name for diagnostics
     * @param entryPoint the entry point, normally "main"
     */
    public Result compile(String source, int kind, String name, String entryPoint) {
        String key = cacheKey(source, kind, entryPoint);
        byte[] cached = cache.get(key);
        if (cached != null) {
            return new Result(cached, "", key, true, null);
        }

        long options = Shaderc.shaderc_compile_options_initialize();
        if (options == 0) {
            return new Result(null, "", key, false,
                    "shaderc_compile_options_initialize returned null");
        }

        long result = 0;
        try {
            Shaderc.shaderc_compile_options_set_target_env(
                    options, Shaderc.shaderc_target_env_vulkan, targetEnvVersion);
            Shaderc.shaderc_compile_options_set_optimization_level(
                    options, Shaderc.shaderc_optimization_level_performance);

            result = Shaderc.shaderc_compile_into_spv(
                    compiler, source, kind, name, entryPoint, options);

            String log = Shaderc.shaderc_result_get_error_message(result);
            log = log == null ? "" : log.trim();

            int status = Shaderc.shaderc_result_get_compilation_status(result);
            if (status != Shaderc.shaderc_compilation_status_success) {
                return new Result(null, log, key, false,
                        "Compilation of " + name + " failed: " + log);
            }

            ByteBuffer spirv = Shaderc.shaderc_result_get_bytes(result);
            if (spirv == null || spirv.remaining() == 0) {
                return new Result(null, log, key, false,
                        "Compilation of " + name + " produced no bytecode");
            }

            // Copy out: the shaderc result owns that memory and is about to be
            // released.
            byte[] bytes = new byte[spirv.remaining()];
            spirv.get(bytes);
            cache.put(key, bytes);

            long warnings = Shaderc.shaderc_result_get_num_warnings(result);
            if (warnings > 0) {
                LOGGER.warn("{} compiled with {} warning(s): {}", name, warnings, log);
            }
            return new Result(bytes, log, key, false, null);

        } finally {
            if (result != 0) {
                Shaderc.shaderc_result_release(result);
            }
            Shaderc.shaderc_compile_options_release(options);
        }
    }

    /**
     * Create a shader module from SPIR-V.
     *
     * @return the module handle, or {@code VK_NULL_HANDLE} on failure
     */
    public long createModule(LogicalDevice device, byte[] spirv) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer code = stack.malloc(spirv.length);
            code.put(spirv).flip();

            VkShaderModuleCreateInfo createInfo = VkShaderModuleCreateInfo.calloc(stack)
                    .sType(VK10.VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO)
                    .pCode(code);

            LongBuffer pModule = stack.mallocLong(1);
            int result = VK10.vkCreateShaderModule(device.device(), createInfo, null, pModule);
            if (result != VK10.VK_SUCCESS) {
                LOGGER.error("vkCreateShaderModule failed: {}", VulkanResult.describe(result));
                return VK10.VK_NULL_HANDLE;
            }
            return pModule.get(0);
        }
    }

    /** How many distinct shaders are held in the session cache. */
    public int cachedShaders() {
        return cache.size();
    }

    @Override
    public void close() {
        Shaderc.shaderc_compiler_release(compiler);
        cache.clear();
    }

    /**
     * A key covering everything that changes the output.
     *
     * <p>Source alone is not enough: the same text compiled for a different
     * target environment produces different bytecode, and a cache that ignored
     * that would hand back the wrong binary.
     */
    private String cacheKey(String source, int kind, String entryPoint) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(source.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            digest.update((byte) kind);
            digest.update(entryPoint.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            digest.update((byte) targetEnvVersion);
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 is required of every JVM, so this cannot happen; if it
            // somehow does, fall back to not caching rather than failing.
            return source + "|" + kind + "|" + entryPoint + "|" + targetEnvVersion;
        }
    }
}
