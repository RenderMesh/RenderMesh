package io.github.micheanl.rendermesh.render.texture

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.GpuFormat
import com.mojang.renderpearl.api.textures.GpuTexture
import com.mojang.renderpearl.api.textures.GpuTextureView
import com.mojang.renderpearl.backend.opengl.GlTextureView
import io.github.micheanl.rendermesh.ffm.Decoding
import io.github.micheanl.rendermesh.material.TextureImage
import io.github.micheanl.rendermesh.render.resource.GpuResources
import java.nio.ByteBuffer
import org.lwjgl.opengl.GL
import org.lwjgl.opengl.GL43C.GL_TEXTURE_2D
import org.lwjgl.opengl.GL43C.glCopyImageSubData
import org.lwjgl.stb.STBImage
import org.lwjgl.system.MemoryStack

internal object TextureUploader {
    class Image(val view: GpuTextureView, val opaque: Boolean)

    @JvmSynthetic
    internal fun requireImageSize(width: Int, height: Int, limit: Int) {
        require(width in 1..limit && height in 1..limit && width.toLong() * height <= 64L * 1024 * 1024)
    }

    fun upload(source: TextureImage?, resources: GpuResources, content: Mipmaps.Content, mipmapped: Boolean = true): Image {
        val limit = RenderSystem.getDevice().deviceInfo.limits().maxTextureSizeForFormat(GpuFormat.RGBA8_UNORM)
        if (source != null && source.pixelBytes > 0) {
            require(source.width <= limit && source.height <= limit)
            return source.pixels().use {
                upload(it.data, source.width, source.height, it.opaque, resources, content, mipmapped)
            }
        }
        return MemoryStack.stackPush().use { stack ->
            if (source == null) return@use upload(stack.malloc(4).putInt(-1).flip(), 1, 1, true, resources, content, mipmapped)
            val bytes = source.bytes
            val w = stack.mallocInt(1)
            val h = stack.mallocInt(1)
            val components = stack.mallocInt(1)
            require(STBImage.stbi_info_from_memory(bytes, w, h, components))
            requireImageSize(w[0], h[0], limit)
            val pixels = requireNotNull(STBImage.stbi_load_from_memory(bytes, w, h, components, 4)) { "Invalid texture" }
            try {
                source.filter(pixels)
                val opaque = components[0] == 3 || components[0] == 1 || Decoding.opaque(pixels)
                upload(pixels, w[0], h[0], opaque, resources, content, mipmapped)
            } finally {
                STBImage.stbi_image_free(pixels)
            }
        }
    }

    private fun upload(
        pixels: ByteBuffer, width: Int, height: Int, opaque: Boolean, resources: GpuResources,
        content: Mipmaps.Content, mipmapped: Boolean,
    ): Image {
        val device = RenderSystem.getDevice()
        val levels = if (mipmapped) Mipmaps.count(width, height) else 1
        if (!opaque && content.opaqueBase) {
            Decoding.fillAlpha(pixels)
        }
        val usage = GpuTexture.USAGE_COPY_DST or GpuTexture.USAGE_COPY_SRC or GpuTexture.USAGE_TEXTURE_BINDING or
            (if (levels > 1) GpuTexture.USAGE_RENDER_ATTACHMENT else 0)
        val texture = resources.track(device.createTexture("Material texture", usage, GpuFormat.RGBA8_UNORM, width, height, 1, levels))
        val encoder = device.createCommandEncoder()
        encoder.writeToTexture(texture, pixels, 0, 0, 0, 0, width, height)
        if (levels > 1) Mipmaps.generate(encoder, texture, content)
        return Image(resources.track(device.createTextureView(texture)), opaque || content.opaqueBase)
    }

    fun duplicate(source: GpuTextureView, resources: GpuResources): GpuTextureView = resources.allocate {
        val device = RenderSystem.getDevice()
        val original = source.texture()
        val gl = source as? GlTextureView
        val direct = gl != null && GL.getCapabilities().let { it.OpenGL43 || it.GL_ARB_copy_image }
        val plan = MipCopy(source.baseMipLevel(), source.mipLevels(), original.mipLevels, gl != null, direct)
        val usage = GpuTexture.USAGE_COPY_DST or GpuTexture.USAGE_TEXTURE_BINDING or
            (if (plan.draw) GpuTexture.USAGE_RENDER_ATTACHMENT else 0)
        val width = maxOf(1, source.getWidth(0))
        val height = maxOf(1, source.getHeight(0))
        val texture = resources.track(device.createTexture("Material binding", usage, original.format, width, height, 1, plan.levels))
        val target = resources.track(device.createTextureView(texture))
        val encoder = device.createCommandEncoder()
        try {
            plan.forEach(width, height) { src, dst, w, h ->
                when {
                    plan.direct -> glCopyImageSubData(checkNotNull(gl).glId(), GL_TEXTURE_2D, src, 0, 0, 0,
                        (target as GlTextureView).glId(), GL_TEXTURE_2D, dst, 0, 0, 0, w, h, 1)
                    plan.draw -> device.createTextureView(original, src, 1).use { from ->
                        device.createTextureView(texture, dst, 1).use { to -> Mipmaps.copy(encoder, from, to) }
                    }
                    else -> encoder.copyTextureToTexture(original, texture, dst, 0, 0, 0, 0, w, h)
                }
            }
        } finally {
            if (plan.draw && gl != null) Mipmaps.restoreLevels(gl, original.mipLevels)
        }
        target
    }
}

internal class MipCopy(val base: Int, val levels: Int, total: Int, gl: Boolean, copyImage: Boolean) {
    private val partial = base != 0 || levels != total
    val direct = !partial && gl && levels > 1 && copyImage
    val draw = partial || gl && levels > 1 && !copyImage

    inline fun forEach(width: Int, height: Int, copy: (Int, Int, Int, Int) -> Unit) {
        for (level in 0 until levels) {
            copy(base + level, level, maxOf(1, width shr level), maxOf(1, height shr level))
        }
    }
}
