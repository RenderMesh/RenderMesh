package io.github.micheanl.rendermesh.render.lighting

import com.mojang.blaze3d.pipeline.RenderPipeline
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.GpuFormat
import com.mojang.renderpearl.api.commands.CommandEncoder
import com.mojang.renderpearl.api.pipeline.ColorTargetState
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology
import com.mojang.renderpearl.api.pipeline.RenderPassLayout
import com.mojang.renderpearl.api.textures.AddressMode
import com.mojang.renderpearl.api.textures.FilterMode
import com.mojang.renderpearl.api.textures.GpuTexture
import com.mojang.renderpearl.api.textures.GpuTextureView
import io.github.micheanl.rendermesh.render.pipeline.ShaderAssets
import io.github.micheanl.rendermesh.render.resource.GpuResources
import io.github.micheanl.rendermesh.render.texture.Mipmaps
import java.nio.ByteBuffer
import java.util.Optional
import kotlin.math.PI
import net.minecraft.client.renderer.BindGroupLayouts
import org.lwjgl.stb.STBImage
import org.lwjgl.system.MemoryStack
import org.lwjgl.system.MemoryUtil

internal object EnvironmentFilter {
    private const val USAGE = GpuTexture.USAGE_TEXTURE_BINDING or GpuTexture.USAGE_RENDER_ATTACHMENT
    private val layout = RenderPassLayout.simple("Environment", GpuFormat.RGBA16_FLOAT, 1)
    private val specular = pipeline("specular", 96)
    private val diffuse = pipeline("irradiance", 512)
    private val sky = pipeline("irradiance", 64)
    private val brdf = pipeline("integrate_brdf", 256)

    private fun pipeline(name: String, samples: Int) = RenderPipeline.builder().apply {
        withLocation(ShaderAssets.id("environment/${name}_$samples"))
        withVertexShader(ShaderAssets.id("core/fullscreen"))
        withFragmentShader(ShaderAssets.id("core/environment"))
        withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
        withCull(false)
        withColorTargetState(ColorTargetState.DEFAULT)
        withShaderDefine(name.uppercase())
        withShaderDefine("SAMPLES", samples)
        if (name != "integrate_brdf") withBindGroupLayout(BindGroupLayouts.SAMPLER0)
        withPushConstantSize(16)
    }.build()

    fun sampler() = RenderSystem.getSamplerCache().getSampler(
        AddressMode.REPEAT, AddressMode.CLAMP_TO_EDGE, FilterMode.LINEAR, FilterMode.LINEAR, true,
    )

    fun source(bytes: ByteBuffer, encoder: CommandEncoder, temporary: GpuResources): GpuTextureView {
        val device = RenderSystem.getDevice()
        val texture = MemoryStack.stackPush().use { stack ->
            val w = stack.mallocInt(1)
            val h = stack.mallocInt(1)
            val components = stack.mallocInt(1)
            require(bytes.isDirect && bytes.hasRemaining() && STBImage.stbi_is_hdr_from_memory(bytes) &&
                STBImage.stbi_info_from_memory(bytes, w, h, components)) { "Expected a Radiance HDR panorama" }
            val limit = device.deviceInfo.limits().maxTextureSizeForFormat(GpuFormat.RGBA32_FLOAT)
            require(w[0] in 1..limit && h[0] in 1..limit && w[0].toLong() * h[0] <= 64L * 1024 * 1024)
            val data = requireNotNull(STBImage.stbi_loadf_from_memory(bytes, w, h, components, 4)) { "Invalid HDR image" }
            try {
                val image = temporary.track(device.createTexture("HDR panorama", USAGE or GpuTexture.USAGE_COPY_DST,
                    GpuFormat.RGBA32_FLOAT, w[0], h[0], 1, Mipmaps.count(w[0], h[0])))
                encoder.writeToTexture(image, MemoryUtil.memByteBuffer(data), 0, 0, 0, 0, w[0], h[0])
                image
            } finally {
                STBImage.stbi_image_free(data)
            }
        }
        Mipmaps.generate(encoder, texture, Mipmaps.Content.LINEAR)
        return temporary.track(device.createTextureView(texture))
    }

    fun radiance(encoder: CommandEncoder, source: GpuTextureView, resources: GpuResources): GpuTextureView {
        val width = minOf(1024, source.getWidth(0))
        val height = minOf(512, source.getHeight(0))
        val levels = minOf(7, Mipmaps.count(width, height))
        return filter(encoder, specular, source, width, height, levels, resources)
    }

    fun irradiance(encoder: CommandEncoder, source: GpuTextureView, resources: GpuResources) =
        filter(encoder, diffuse, source, 64, 32, 1, resources)

    fun lookup(encoder: CommandEncoder, resources: GpuResources) = filter(encoder, brdf, null, 128, 128, 1, resources)

    fun integrateSky(encoder: CommandEncoder, source: GpuTextureView, output: GpuTextureView) {
        val angle = (2 * PI * PI / source.getWidth(0) / source.getHeight(0)).toFloat()
        encoder.createRenderPass({ "Sky irradiance" }, layout, output, Optional.empty()).use { pass ->
            pass.setPipeline(RenderSystem.getCompiledPipeline(sky, pass.activeSubpass()))
            pass.setUniform("Sampler0", source, sampler())
            MemoryStack.stackPush().use { stack ->
                pass.pushConstants(stack.malloc(16).putFloat(1f / output.getWidth(0)).putFloat(1f / output.getHeight(0))
                    .putFloat(0f).putFloat(angle).flip())
            }
            pass.draw(3, 1, 0, 0)
        }
    }

    private fun filter(
        encoder: CommandEncoder, pipeline: RenderPipeline, source: GpuTextureView?,
        width: Int, height: Int, levels: Int, resources: GpuResources,
    ): GpuTextureView {
        val device = RenderSystem.getDevice()
        val output = resources.track(device.createTexture("Environment light", USAGE, GpuFormat.RGBA16_FLOAT,
            width, height, 1, levels))
        val angle = if (source == null) 0f else (2 * PI * PI / source.getWidth(0) / source.getHeight(0)).toFloat()
        MemoryStack.stackPush().use { stack ->
            val constants = stack.malloc(16)
            for (level in 0 until levels) {
                device.createTextureView(output, level, 1).use { view ->
                    encoder.createRenderPass({ "Filter environment" }, layout, view, Optional.empty()).use { pass ->
                        pass.setPipeline(RenderSystem.getCompiledPipeline(pipeline, pass.activeSubpass()))
                        if (source != null) pass.setUniform("Sampler0", source, sampler())
                        constants.clear().putFloat(1f / output.getWidth(level)).putFloat(1f / output.getHeight(level))
                            .putFloat(level.toFloat() / maxOf(1, levels - 1)).putFloat(angle)
                        pass.pushConstants(constants.flip())
                        pass.draw(3, 1, 0, 0)
                    }
                }
            }
        }
        return resources.track(device.createTextureView(output))
    }
}
