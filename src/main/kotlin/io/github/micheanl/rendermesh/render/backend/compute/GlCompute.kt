package io.github.micheanl.rendermesh.render.backend.compute

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.buffers.GpuBuffer
import io.github.micheanl.rendermesh.mixins.opengl.GlBufferAccess
import io.github.micheanl.rendermesh.render.pipeline.ShaderAssets
import java.nio.ByteBuffer
import org.lwjgl.opengl.GL
import org.lwjgl.opengl.GL43C.*

internal class GlCompute private constructor(private val program: Int) : ComputeProgram {
    private val phase = glGetUniformLocation(program, "command")
    override val limit = glGetInteger64(GL_MAX_SHADER_STORAGE_BLOCK_SIZE)

    private var previous = 0
    private var storage = 0
    private var binding = 0
    private var start = 0L
    private var length = 0L

    override fun begin() {
        previous = glGetInteger(GL_CURRENT_PROGRAM)
        storage = glGetInteger(GL_SHADER_STORAGE_BUFFER_BINDING)
        binding = glGetIntegeri(GL_SHADER_STORAGE_BUFFER_BINDING, 0)
        if (binding != 0) {
            start = glGetInteger64i(GL_SHADER_STORAGE_BUFFER_START, 0)
            length = glGetInteger64i(GL_SHADER_STORAGE_BUFFER_SIZE, 0)
        }
        glUseProgram(program)
    }

    override fun end() {
        glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT or GL_BUFFER_UPDATE_BARRIER_BIT)
        glUseProgram(previous)
        if (binding != 0 && length > 0L) glBindBufferRange(GL_SHADER_STORAGE_BUFFER, 0, binding, start, length)
        else glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 0, binding)
        glBindBuffer(GL_SHADER_STORAGE_BUFFER, storage)
    }

    override fun allocate(size: Long) = object : ComputeBuffer {
        override val buffer = RenderSystem.getDevice().createBuffer(PhysicsStorage,
            GpuBuffer.USAGE_COPY_DST or GpuBuffer.USAGE_COPY_SRC, size)

        override fun execute(commands: ByteBuffer, instances: Int) {
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 0, (buffer as GlBufferAccess).bufferName())
            var offset = 0
            while (offset < commands.limit()) {
                glUniform3ui(phase, commands.getInt(offset + 4), commands.getInt(offset + 8), commands.getInt(offset + 12))
                glDispatchCompute(commands.getInt(offset), instances, 1)
                offset += 16
                if (offset < commands.limit()) glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT)
            }
        }

        override fun close() = buffer.close()
    }

    override fun close() = glDeleteProgram(program)

    companion object {
        fun create(file: String): GlCompute? {
            val caps = GL.getCapabilities()
            if (!caps.OpenGL43 && !(caps.GL_ARB_compute_shader && caps.GL_ARB_shader_storage_buffer_object)) return null
            val version = if (caps.OpenGL43) "#version 430 core" else """
                #version 330 core
                #extension GL_ARB_compute_shader : require
                #extension GL_ARB_shader_storage_buffer_object : require
                #extension GL_ARB_shading_language_420pack : require
            """.trimIndent()
            val source = ShaderAssets.source("core/$file").replaceFirst("#version 450", version)
            val shader = glCreateShader(GL_COMPUTE_SHADER)
            val program = glCreateProgram()
            try {
                glShaderSource(shader, source)
                glCompileShader(shader)
                check(glGetShaderi(shader, GL_COMPILE_STATUS) != 0) { glGetShaderInfoLog(shader) }
                glAttachShader(program, shader)
                glLinkProgram(program)
                check(glGetProgrami(program, GL_LINK_STATUS) != 0) { glGetProgramInfoLog(program) }
                return GlCompute(program)
            } catch (failure: Throwable) {
                glDeleteProgram(program)
                throw failure
            } finally {
                glDeleteShader(shader)
            }
        }
    }
}
