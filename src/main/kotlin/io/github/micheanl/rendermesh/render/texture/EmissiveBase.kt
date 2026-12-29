package io.github.micheanl.rendermesh.render.texture

import com.mojang.blaze3d.pipeline.RenderPipeline
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.GpuFormat
import com.mojang.renderpearl.api.pipeline.BindGroupLayout
import com.mojang.renderpearl.api.pipeline.ColorTargetState
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology
import com.mojang.renderpearl.api.pipeline.RenderPassLayout
import com.mojang.renderpearl.api.pipeline.UniformType
import com.mojang.renderpearl.api.commands.RenderPassDescriptor
import com.mojang.renderpearl.api.textures.GpuTexture
import com.mojang.renderpearl.api.textures.GpuTextureView
import io.github.micheanl.rendermesh.render.pipeline.ShaderAssets
import io.github.micheanl.rendermesh.render.resource.GpuResources
import io.github.micheanl.rendermesh.render.texture.Mipmaps.Content
import net.minecraft.client.renderer.texture.TextureHandle

internal object EmissiveBase {
    class Maps(val base: GpuTextureView, val combined: GpuTextureView?)

    private val layouts = (1..2).associateWith { RenderPassLayout.simple("Emissive layers $it", GpuFormat.RGBA8_UNORM, it) }
    private val pipelines = (1..3).associateWith { mask ->
        RenderPipeline.builder().apply {
            withLocation(ShaderAssets.id("emissive_base/$mask"))
            withVertexShader(ShaderAssets.id("core/fullscreen"))
            withFragmentShader(ShaderAssets.id("core/emissive_base"))
            val layout = BindGroupLayout.builder().withUniform("Sampler0", UniformType.COMBINED_IMAGE_SAMPLER)
            if (mask and 1 != 0) {
                withShaderDefine("EMISSION_MAP")
                layout.withUniform("EmissionMap", UniformType.COMBINED_IMAGE_SAMPLER)
            }
            if (mask and 2 != 0) {
                withShaderDefine("EMISSION_LAYER")
                layout.withUniform("EmissionLayer", UniformType.COMBINED_IMAGE_SAMPLER)
            }
            withBindGroupLayout(layout.build())
            withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
            withCull(false)
            withColorTargetStates(0, if (mask == 1) 0 else 1) { ColorTargetState.DEFAULT }
        }.build()
    }

    fun bake(
        base: TextureHandle, emission: TextureHandle?, overlay: TextureHandle?, content: Content, resources: GpuResources,
    ): Maps {
        val device = RenderSystem.getDevice()
        val views = listOfNotNull(base.textureView(), emission?.textureView(), overlay?.textureView())
        val width = views.maxOf { it.getWidth(0) }
        val height = views.maxOf { it.getHeight(0) }
        val levels = Mipmaps.count(width, height)
        val usage = GpuTexture.USAGE_TEXTURE_BINDING or GpuTexture.USAGE_RENDER_ATTACHMENT
        fun target(name: String) = resources.track(device.createTexture(name, usage, GpuFormat.RGBA8_UNORM, width, height, 1, levels))
        val albedo = target("Emissive albedo")
        val combined = if (overlay == null) null else target("Combined emission")
        val encoder = device.createCommandEncoder()
        val mask = (if (emission == null) 0 else 1) or (if (overlay == null) 0 else 2)
        GpuResources().use { temp ->
            val pass = RenderPassDescriptor.builder({ "Emissive albedo" }, layouts.getValue(if (combined == null) 1 else 2))
            fun attach(image: GpuTexture) = pass.withAttachment(temp.track(device.createTextureView(image, 0, 1)))
            attach(albedo)
            if (combined != null) attach(combined)
            encoder.createRenderPass(pass.build()).use {
                it.setPipeline(RenderSystem.getCompiledPipeline(pipelines.getValue(mask), it.activeSubpass()))
                it.setUniform("Sampler0", base.textureView(), base.sampler())
                if (emission != null) it.setUniform("EmissionMap", emission.textureView(), emission.sampler())
                if (overlay != null) it.setUniform("EmissionLayer", overlay.textureView(), overlay.sampler())
                it.draw(3, 1, 0, 0)
            }
        }
        Mipmaps.generate(encoder, albedo, content)
        if (combined != null) Mipmaps.generate(encoder, combined, Content.SRGB)
        return Maps(resources.track(device.createTextureView(albedo)), combined?.let { resources.track(device.createTextureView(it)) })
    }
}
