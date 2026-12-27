package io.github.micheanl.rendermesh.render.lighting

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.GpuFormat
import com.mojang.renderpearl.api.commands.CommandEncoder
import com.mojang.renderpearl.api.textures.GpuTexture
import io.github.micheanl.rendermesh.render.resource.GpuResources
import io.github.micheanl.rendermesh.render.texture.Mipmaps

internal class RadiancePyramid(
    label: String, width: Int, height: Int, resources: GpuResources, levels: Int = 8,
) {
    private val device = RenderSystem.getDevice()
    private val count = minOf(levels, Mipmaps.count(width, height))
    private val usage = GpuTexture.USAGE_TEXTURE_BINDING or GpuTexture.USAGE_RENDER_ATTACHMENT
    private val texture = resources.track(device.createTexture(label, usage, GpuFormat.RGBA16_FLOAT, width, height, 1, count))
    val view = resources.track(device.createTextureView(texture))
    private val mips = Array(count) { level -> resources.track(device.createTextureView(texture, level, 1)) }
    private val scratch = Array(count / 2) {
        val level = 1 + it * 2
        WorldFrame.attachment("Radiance filter", GpuFormat.RGBA16_FLOAT, maxOf(1, width shr level), maxOf(1, height shr level), resources)
    }
    val target get() = mips[0]

    fun filter(encoder: CommandEncoder) {
        for (level in 1 until count step 2) {
            val temporary = scratch[level / 2]
            Mipmaps.linear(encoder, mips[level - 1], temporary)
            Mipmaps.copy(encoder, temporary, mips[level])
            if (level + 1 < count) Mipmaps.linear(encoder, temporary, mips[level + 1])
        }
    }
}
