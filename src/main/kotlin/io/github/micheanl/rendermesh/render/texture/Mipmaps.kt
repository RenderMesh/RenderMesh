package io.github.micheanl.rendermesh.render.texture

import com.mojang.blaze3d.pipeline.RenderPipeline
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.GpuFormat
import com.mojang.renderpearl.api.commands.CommandEncoder
import com.mojang.renderpearl.api.pipeline.ColorTargetState
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology
import com.mojang.renderpearl.api.pipeline.RenderPassLayout
import com.mojang.renderpearl.api.textures.FilterMode
import com.mojang.renderpearl.api.textures.GpuTexture
import com.mojang.renderpearl.api.textures.GpuTextureView
import com.mojang.renderpearl.backend.opengl.GlTextureView
import io.github.micheanl.rendermesh.render.pipeline.ShaderAssets
import io.github.micheanl.rendermesh.render.pipeline.SceneEncoding
import java.util.Optional
import net.minecraft.client.renderer.BindGroupLayouts
import net.minecraft.client.renderer.RenderPassLayouts
import org.lwjgl.opengl.GL33C.*

internal object Mipmaps {
    private val shader = ShaderAssets.id("core/mipmap")
    enum class Content(val opaqueBase: Boolean = false) {
        COLOR, OPAQUE(true), LINEAR, NORMAL, PBR_NORMAL(true), SRGB, LAB_NORMAL, LAB_SPECULAR
    }

    private val scales = Content.entries.associateWith { pipeline(it.name.lowercase()) }
    private val copy = pipeline("copy")
    private val decode = SceneEncoding.entries.associateWith { pipeline(it.name.lowercase(), it) }
    private val hdr = RenderPassLayout.simple("HDR mipmap", GpuFormat.RGBA32_FLOAT, 1)
    private val half = RenderPassLayout.simple("Radiance mipmap", GpuFormat.RGBA16_FLOAT, 1)

    private fun pipeline(operation: String, encoding: SceneEncoding? = null) = RenderPipeline.builder().apply {
        withLocation(ShaderAssets.id(if (encoding == null) "mipmap/$operation" else "scene/$operation"))
        withVertexShader(ShaderAssets.id("core/fullscreen"))
        withFragmentShader(if (encoding == null) shader else ShaderAssets.id("core/scene_color"))
        if (encoding == null) withShaderDefine(operation.uppercase() + "_LEVEL") else encoding.configure(this)
        withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
        withCull(false)
        withBindGroupLayout(BindGroupLayouts.SAMPLER0)
        withColorTargetState(ColorTargetState.DEFAULT)
    }.build()

    fun count(width: Int, height: Int) = Int.SIZE_BITS - maxOf(width, height).countLeadingZeroBits()

    fun generate(encoder: CommandEncoder, texture: GpuTexture, content: Content = Content.COLOR) {
        val levels = texture.mipLevels
        if (levels == 1) return
        val scale = scales.getValue(content)
        val device = RenderSystem.getDevice()
        val usage = GpuTexture.USAGE_TEXTURE_BINDING or GpuTexture.USAGE_RENDER_ATTACHMENT
        device.createTexture("Mip levels", usage, texture.format, texture.getWidth(1), texture.getHeight(1), 1, levels - 1).use { scratch ->
            for (level in 1 until levels step 2) {
                device.createTextureView(scratch, level - 1, 1).use { intermediate ->
                    device.createTextureView(texture, level - 1, 1).use { source ->
                        draw(encoder, source, intermediate, scale)
                        if (level + 2 >= levels && source is GlTextureView) restoreLevels(source, levels)
                    }
                    device.createTextureView(texture, level, 1).use { draw(encoder, intermediate, it, copy) }
                    if (level + 1 < levels) {
                        device.createTextureView(texture, level + 1, 1).use { draw(encoder, intermediate, it, scale) }
                    }
                }
            }
        }
    }

    fun restoreLevels(view: GlTextureView, levels: Int) {
        val previous = glGetInteger(GL_TEXTURE_BINDING_2D)
        glBindTexture(GL_TEXTURE_2D, view.glId())
        try {
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_BASE_LEVEL, 0)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAX_LEVEL, levels - 1)
        } finally {
            glBindTexture(GL_TEXTURE_2D, previous)
        }
    }

    fun downsample(encoder: CommandEncoder, source: GpuTextureView, target: GpuTextureView) {
        draw(encoder, source, target, scales.getValue(Content.SRGB))
    }

    fun decode(encoder: CommandEncoder, source: GpuTextureView, target: GpuTextureView, encoding: SceneEncoding) {
        draw(encoder, source, target, decode.getValue(encoding))
    }

    fun linear(encoder: CommandEncoder, source: GpuTextureView, target: GpuTextureView) {
        draw(encoder, source, target, scales.getValue(Content.LINEAR))
    }

    fun copy(encoder: CommandEncoder, source: GpuTextureView, target: GpuTextureView) {
        draw(encoder, source, target, copy)
    }

    private fun draw(encoder: CommandEncoder, source: GpuTextureView, target: GpuTextureView, pipeline: RenderPipeline) {
        val layout = when (target.texture().format) {
            GpuFormat.RGBA32_FLOAT -> hdr
            GpuFormat.RGBA16_FLOAT -> half
            else -> RenderPassLayouts.COLOR_ONLY
        }
        encoder.createRenderPass({ "Model mipmap" }, layout, target, Optional.empty()).use { pass ->
            pass.setPipeline(RenderSystem.getCompiledPipeline(pipeline, pass.activeSubpass()))
            pass.setUniform("Sampler0", source, RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST))
            pass.draw(3, 1, 0, 0)
        }
    }
}
