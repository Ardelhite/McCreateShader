package com.novacraft.client.render.backend.vulkan;

import com.mojang.logging.LogUtils;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.shaderc.Shaderc;
import org.lwjgl.vulkan.*;
import org.slf4j.Logger;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;

import static com.novacraft.client.render.backend.vulkan.VulkanUtil.vkCheck;

/**
 * Manages SPIR-V shader module creation.
 * Supports runtime GLSL → SPIR-V compilation via shaderc.
 */
public final class VulkanShader {

    private static final Logger LOGGER = LogUtils.getLogger();

    private final VulkanDevice vulkanDevice;

    public VulkanShader(VulkanDevice vulkanDevice) {
        this.vulkanDevice = vulkanDevice;
    }

    /**
     * Compile GLSL source to SPIR-V bytecode using shaderc.
     * @param source GLSL source code
     * @param shaderType shaderc shader kind (e.g., Shaderc.shaderc_vertex_shader)
     * @param filename source filename for error messages
     * @return SPIR-V bytecode as ByteBuffer
     */
    public ByteBuffer compileGlslToSpirv(String source, int shaderType, String filename) {
        long compiler = Shaderc.shaderc_compiler_initialize();
        if (compiler == 0) {
            throw new RuntimeException("Failed to initialize shaderc compiler");
        }

        try {
            long options = Shaderc.shaderc_compile_options_initialize();
            Shaderc.shaderc_compile_options_set_target_env(options,
                    Shaderc.shaderc_target_env_vulkan, Shaderc.shaderc_env_version_vulkan_1_2);
            Shaderc.shaderc_compile_options_set_optimization_level(options,
                    Shaderc.shaderc_optimization_level_performance);

            long result = Shaderc.shaderc_compile_into_spv(compiler, source, shaderType,
                    filename, "main", options);

            if (Shaderc.shaderc_result_get_compilation_status(result) !=
                    Shaderc.shaderc_compilation_status_success) {
                String errorMsg = Shaderc.shaderc_result_get_error_message(result);
                Shaderc.shaderc_result_release(result);
                Shaderc.shaderc_compile_options_release(options);
                throw new RuntimeException("Shader compilation failed for " + filename + ": " + errorMsg);
            }

            ByteBuffer spirv = Shaderc.shaderc_result_get_bytes(result);
            if (spirv == null) {
                Shaderc.shaderc_result_release(result);
                Shaderc.shaderc_compile_options_release(options);
                throw new RuntimeException("Shader compilation produced null result for " + filename);
            }

            // Copy to a new buffer since the result will be released
            ByteBuffer copy = ByteBuffer.allocateDirect(spirv.remaining());
            copy.put(spirv);
            copy.flip();

            Shaderc.shaderc_result_release(result);
            Shaderc.shaderc_compile_options_release(options);

            int warnings = 0; // could parse from result
            LOGGER.debug("Compiled {} → SPIR-V ({} bytes)", filename, copy.remaining());
            return copy;
        } finally {
            Shaderc.shaderc_compiler_release(compiler);
        }
    }

    /**
     * Create a VkShaderModule from SPIR-V bytecode.
     * @param spirvCode SPIR-V bytecode
     * @return shader module handle
     */
    public long createShaderModule(ByteBuffer spirvCode) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkShaderModuleCreateInfo createInfo = VkShaderModuleCreateInfo.calloc(stack)
                    .sType(VK12.VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO)
                    .pCode(spirvCode);

            LongBuffer pModule = stack.mallocLong(1);
            vkCheck(VK12.vkCreateShaderModule(vulkanDevice.getDevice(), createInfo, null, pModule),
                    "vkCreateShaderModule");
            return pModule.get(0);
        }
    }

    /**
     * Compile GLSL and create a shader module in one step.
     */
    public long createFromGlsl(String glslSource, int shaderType, String filename) {
        ByteBuffer spirv = compileGlslToSpirv(glslSource, shaderType, filename);
        return createShaderModule(spirv);
    }

    /**
     * Destroy a shader module.
     */
    public void destroyShaderModule(long module) {
        if (module != VK12.VK_NULL_HANDLE) {
            VK12.vkDestroyShaderModule(vulkanDevice.getDevice(), module, null);
        }
    }
}
