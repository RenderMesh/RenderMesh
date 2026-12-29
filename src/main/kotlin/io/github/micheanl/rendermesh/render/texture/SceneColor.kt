package io.github.micheanl.rendermesh.render.texture

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.GpuFormat
import com.mojang.renderpearl.api.commands.CommandEncoder
import com.mojang.renderpearl.api.textures.GpuTexture
import com.mojang.renderpearl.api.textures.GpuTextureView
import io.github.micheanl.rendermesh.render.resource.GpuResources
import io.github.micheanl.rendermesh.render.pipeline.SceneEncoding
import io.github.micheanl.rendermesh.render.pipeline.SceneTarget
import kotlin.math.ceil

internal class SceneColor : AutoCloseable {
    private val resources = GpuResources()
    private var storage: Storage? = null

    fun capture(encoder: CommandEncoder, scene: SceneTarget, roughness: Float): GpuTextureView {
        val source = scene.color.texture()
        val hdr = scene.encoding != SceneEncoding.SRGB
        val format = if (hdr) GpuFormat.RGBA16_FLOAT else source.format
        val width = source.getWidth(0)
        val height = source.getHeight(0)
        val levels = 1 + ceil(roughness * (Mipmaps.count(width, height) - 1)).toInt()
        val current = storage
        val target = if (current == null || current.format != format || current.width != width ||
            current.height != height || current.levels < levels) {
            close()
            resources.allocate { Storage(width, height, format, levels, resources) }.also { storage = it }
        } else current
        if (hdr) Mipmaps.decode(encoder, scene.color, target.mips[0], scene.encoding)
        else encoder.copyTextureToTexture(source, target.texture, 0, 0, 0, 0, 0, width, height)
        fun blur(from: GpuTextureView, to: GpuTextureView) {
            if (hdr) Mipmaps.linear(encoder, from, to) else Mipmaps.downsample(encoder, from, to)
        }
        for (level in 1 until levels step 2) {
            val intermediate = target.scratch[level / 2]
            blur(target.mips[level - 1], intermediate)
            Mipmaps.copy(encoder, intermediate, target.mips[level])
            if (level + 1 < levels) blur(intermediate, target.mips[level + 1])
        }
        return target.view
    }

    override fun close() {
        storage = null
        resources.close()
    }

    private class Storage(val width: Int, val height: Int, val format: GpuFormat, val levels: Int, resources: GpuResources) {
        val texture: GpuTexture
        val view: GpuTextureView
        val mips: Array<GpuTextureView>
        val scratch: Array<GpuTextureView>

        init {
            val device = RenderSystem.getDevice()
            val usage = GpuTexture.USAGE_TEXTURE_BINDING or GpuTexture.USAGE_RENDER_ATTACHMENT
            texture = resources.track(device.createTexture("Scene color", usage or GpuTexture.USAGE_COPY_DST,
                format, width, height, 1, levels))
            view = resources.track(device.createTextureView(texture))
            mips = Array(levels) { if (levels == 1) view else resources.track(device.createTextureView(texture, it, 1)) }
            scratch = if (levels == 1) emptyArray() else {
                val buffer = resources.track(device.createTexture("Refraction blur", usage, format,
                    texture.getWidth(1), texture.getHeight(1), 1, levels - 1))
                Array(levels / 2) { resources.track(device.createTextureView(buffer, it * 2, 1)) }
            }
        }
    }
}
