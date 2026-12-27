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
import java.util.Optional
import net.minecraft.client.renderer.RenderPassLayouts
import net.minecraft.client.renderer.texture.TextureHandle

internal object EmissiveBase {
    private val pipeline = RenderPipeline.builder().apply {
        withLocation(ShaderAssets.id("emissive_base"))
        withVertexShader(ShaderAssets.id("core/fullscreen"))
        withFragmentShader(ShaderAssets.id("core/emissive_base"))
        withBindGroupLayout(BindGroupLayout.builder()
            .withUniform("Sampler0", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("EmissionMap", UniformType.COMBINED_IMAGE_SAMPLER).build())
        withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
        withCull(false)
        withColorTargetState(ColorTargetState.DEFAULT)
    }.build()

    fun bake(base: TextureHandle, emission: TextureHandle, resources: GpuResources): GpuTextureView {
        val device = RenderSystem.getDevice()
        val color = base.textureView()
        val glow = emission.textureView()
        val size = if (glow.getWidth(0).toLong() * glow.getHeight(0) > color.getWidth(0).toLong() * color.getHeight(0)) glow else color
        val width = size.getWidth(0)
        val height = size.getHeight(0)
        val levels = Mipmaps.count(width, height)
        val usage = GpuTexture.USAGE_TEXTURE_BINDING or GpuTexture.USAGE_RENDER_ATTACHMENT
        val target = resources.track(device.createTexture("Emissive albedo", usage, GpuFormat.RGBA8_UNORM, width, height, 1, levels))
        val encoder = device.createCommandEncoder()
        device.createTextureView(target, 0, 1).use { view ->
            encoder.createRenderPass({ "Emissive albedo" }, RenderPassLayouts.COLOR_ONLY, view, Optional.empty()).use { pass ->
                pass.setPipeline(RenderSystem.getCompiledPipeline(pipeline, pass.activeSubpass()))
                pass.setUniform("Sampler0", color, base.sampler())
                pass.setUniform("EmissionMap", glow, emission.sampler())
                pass.draw(3, 1, 0, 0)
            }
        }
        Mipmaps.generate(encoder, target)
        return resources.track(device.createTextureView(target))
    }
}
