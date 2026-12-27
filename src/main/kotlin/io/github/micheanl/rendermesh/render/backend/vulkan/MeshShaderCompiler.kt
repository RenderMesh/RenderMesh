package io.github.micheanl.rendermesh.render.backend.vulkan

import com.mojang.blaze3d.pipeline.RenderPipeline
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline.CreateInfo
import io.github.micheanl.rendermesh.render.pipeline.ShaderAssets
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import net.minecraft.client.renderer.ShaderDefines
import org.lwjgl.system.MemoryStack
import org.lwjgl.util.shaderc.Shaderc.*

internal object MeshShaderCompiler {
    private val programs = ConcurrentHashMap<String, ShaderDefines>()
    private val source by lazy {
        ShaderAssets.source("core/meshlet.vsh")
            .replace("layout(std140) uniform Lighting", "BINDING(Lighting) layout(std140) uniform Lighting")
    }

    fun register(pipeline: RenderPipeline) {
        val name = pipeline.location.toString()
        val previous = programs.putIfAbsent(name, pipeline.shaderDefines)
        check(previous == null || previous == pipeline.shaderDefines) { "Conflicting mesh pipeline: $name" }
    }

    @JvmStatic
    fun handles(info: CreateInfo) = programs.containsKey(info.name())

    @JvmStatic
    fun compile(info: CreateInfo): ByteBuffer {
        val defines = programs.getValue(info.name())
        val compiler = shaderc_compiler_initialize()
        check(compiler != 0L)
        val options = shaderc_compile_options_initialize()
        try {
            check(options != 0L)
            shaderc_compile_options_set_target_env(options, shaderc_target_env_vulkan, shaderc_env_version_vulkan_1_2)
            shaderc_compile_options_set_optimization_level(options, shaderc_optimization_level_performance)
            fun define(key: String, value: String = "1") = shaderc_compile_options_add_macro_definition(options, key, value)
            define("MESH_STAGE")
            for (flag in defines.flags()) define(flag)
            for ((key, value) in defines.values()) define(key, value)
            for (uniform in info.uniforms()) define("BIND_" + uniform.name(), uniform.binding().toString())
            val result = shaderc_compile_into_spv(compiler, source, shaderc_mesh_shader, info.name(), "main", options)
            check(result != 0L)
            try {
                check(shaderc_result_get_compilation_status(result) == shaderc_compilation_status_success) {
                    "${info.name()}: ${shaderc_result_get_error_message(result).orEmpty()}"
                }
                val bytes = requireNotNull(shaderc_result_get_bytes(result))
                return MemoryStack.stackGet().malloc(bytes.remaining()).put(bytes).flip()
            } finally {
                shaderc_result_release(result)
            }
        } finally {
            if (options != 0L) shaderc_compile_options_release(options)
            shaderc_compiler_release(compiler)
        }
    }
}
