package io.github.micheanl.rendermesh.render.texture

import com.mojang.blaze3d.pipeline.RenderPipeline
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.GpuFormat
import com.mojang.renderpearl.api.pipeline.BindGroupLayout
import com.mojang.renderpearl.api.pipeline.ColorTargetState
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology
import com.mojang.renderpearl.api.pipeline.UniformType
import com.mojang.renderpearl.api.textures.GpuTexture
import com.mojang.renderpearl.api.textures.GpuTextureView
import io.github.micheanl.rendermesh.render.pipeline.ShaderAssets
import io.github.micheanl.rendermesh.render.resource.GpuResources
import io.github.micheanl.rendermesh.render.material.mipmapContent
import io.github.micheanl.rendermesh.render.texture.Mipmaps.Content
import io.github.micheanl.rendermesh.material.AlphaMode
import io.github.micheanl.rendermesh.material.Material
import io.github.micheanl.rendermesh.material.MetallicRoughness
import io.github.micheanl.rendermesh.material.PackedPbr
import io.github.micheanl.rendermesh.material.PbrFormat
import io.github.micheanl.rendermesh.material.Specular
import io.github.micheanl.rendermesh.material.TextureSampler
import java.util.Optional
import net.minecraft.client.renderer.BindGroupLayouts
import net.minecraft.client.renderer.RenderPassLayouts
import org.joml.Vector4f
import org.lwjgl.system.MemoryStack

internal object TranslucentTexture {
    private const val PARAMETER_BYTES = 32
    private val plain = pipeline(null)
    private val masked = pipeline(null, maskOnly = true)
    private val packed = PbrFormat.entries.associateWith { pipeline(it) }

    private fun pipeline(format: PbrFormat?, maskOnly: Boolean = false) = RenderPipeline.builder().apply {
        val name = if (maskOnly) "mask" else format?.name?.lowercase() ?: "base"
        withLocation(ShaderAssets.id("translucent/$name"))
        withVertexShader(ShaderAssets.id("core/fullscreen"))
        withFragmentShader(ShaderAssets.id("core/translucent"))
        withBindGroupLayout(BindGroupLayouts.SAMPLER0)
        if (maskOnly) withShaderDefine("MASK_ONLY") else {
            val layout = BindGroupLayout.builder().withUniform("TransmittanceMap", UniformType.COMBINED_IMAGE_SAMPLER)
            if (format != null) {
                withShaderDefine(format.name)
                layout.withUniform("PropertiesMap", UniformType.COMBINED_IMAGE_SAMPLER)
            }
            withBindGroupLayout(layout.build())
        }
        withPushConstantSize(PARAMETER_BYTES)
        withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
        withCull(false)
        withColorTargetState(ColorTargetState.DEFAULT)
    }.build()

    fun bake(
        material: Material, transmission: GpuTextureView?, textures: GpuTextures, resources: GpuResources,
    ): GpuTextureView {
        val source = (material.surface as? PackedPbr)?.takeIf { transmission != null && !material.unlit }
        val specular = source?.specular
        val base = textures.view(material.baseColorMap, material.alphaMode.mipmapContent)
        val state = material.baseColorMap?.sampler ?: source?.primaryMap?.sampler ?: TextureSampler.DEFAULT
        val type = if (source?.format == PbrFormat.LAB_PBR) Content.LAB_SPECULAR else Content.LINEAR
        val properties = specular?.let { textures.view(it, type) }
        val inputs = listOfNotNull(base, transmission, properties)
        val largest = inputs.maxBy { it.getWidth(0).toLong() * it.getHeight(0) }
        val width = largest.getWidth(0)
        val height = largest.getHeight(0)
        val levels = if (state.mipFilter == null) 1 else Mipmaps.count(width, height)
        val device = RenderSystem.getDevice()
        val usage = GpuTexture.USAGE_TEXTURE_BINDING or GpuTexture.USAGE_RENDER_ATTACHMENT
        val target = resources.track(device.createTexture("Translucent model", usage, GpuFormat.RGBA8_UNORM, width, height, 1, levels))
        val sampler = textures.sampler(state, Content.COLOR)
        val transmissionSampler = source?.transmission?.let { textures.sampler(it) } ?: sampler
        val pipeline = when {
            transmission == null -> masked
            specular == null -> plain
            else -> packed.getValue(source.format)
        }
        val encoder = device.createCommandEncoder()
        device.createTextureView(target, 0, 1).use { view ->
            encoder.createRenderPass({ "Model alpha coverage" }, RenderPassLayouts.COLOR_ONLY, view, Optional.empty()).use { pass ->
                pass.setPipeline(RenderSystem.getCompiledPipeline(pipeline, pass.activeSubpass()))
                pass.setUniform("Sampler0", base, sampler)
                if (transmission != null) pass.setUniform("TransmittanceMap", transmission, transmissionSampler)
                if (properties != null) pass.setUniform("PropertiesMap", properties, textures.sampler(specular, type))
                MemoryStack.stackPush().use { stack ->
                    val params = stack.malloc(PARAMETER_BYTES)
                    val color = material.writeColor(Vector4f())
                    params.putFloat(color.x).putFloat(color.y).putFloat(color.z).putFloat(color.w)
                    val cutoff = when (material.alphaMode) {
                        AlphaMode.OPAQUE -> 0f
                        AlphaMode.MASK -> maxOf(0f, material.cutoff)
                        AlphaMode.BLEND -> -1f
                    }
                    val spec = (material.surface as? MetallicRoughness)?.specular ?: Specular.DEFAULT
                    val through = 1f - minOf(1f, spec.reflectance * maxOf(spec.color.x(), spec.color.y(), spec.color.z())) * spec.strength
                    params.putFloat(1f / width).putFloat(1f / height).putFloat(cutoff).putFloat(through)
                    pass.pushConstants(params.flip())
                }
                pass.draw(3, 1, 0, 0)
            }
        }
        Mipmaps.generate(encoder, target)
        return resources.track(device.createTextureView(target))
    }
}
