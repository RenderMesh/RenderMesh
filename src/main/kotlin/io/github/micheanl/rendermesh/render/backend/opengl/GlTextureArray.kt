package io.github.micheanl.rendermesh.render.backend.opengl

import com.mojang.renderpearl.api.GpuFormat
import com.mojang.renderpearl.api.textures.GpuTexture
import com.mojang.renderpearl.api.textures.GpuTextureView
import com.mojang.renderpearl.backend.api.GpuDeviceBackend
import com.mojang.renderpearl.backend.opengl.GlStateManager
import com.mojang.renderpearl.backend.opengl.GlTextureView
import io.github.micheanl.rendermesh.render.resource.GpuResources
import org.lwjgl.opengl.GL
import org.lwjgl.opengl.GL43C.*

internal object GlTextureArray {
    const val ARRAY_USAGE = 1 shl 30
    @JvmField val ALLOCATION: ScopedValue<Allocation> = ScopedValue.newInstance()

    interface OwnedView {
        fun belongsTo(device: GpuDeviceBackend): Boolean
    }

    class Allocation(val layers: Int, val levels: Int) {
        private var manager: GlStateManager? = null
        private var previous = 0
        private var name = 0

        fun bind(state: GlStateManager, texture: Int) {
            manager = state
            name = texture
            previous = glGetInteger(GL_TEXTURE_BINDING_2D_ARRAY)
            glBindTexture(GL_TEXTURE_2D_ARRAY, texture)
        }

        fun allocate(device: GpuDeviceBackend, width: Int, height: Int): GpuTexture {
            val usage = GpuTexture.USAGE_COPY_DST or GpuTexture.USAGE_TEXTURE_BINDING or ARRAY_USAGE
            try {
                return ScopedValue.where(ALLOCATION, this).call<GpuTexture, RuntimeException> {
                    device.createTexture("Material layers", usage, GpuFormat.RGBA8_UNORM, width, height, layers, levels)
                }
            } catch (failure: Throwable) {
                manager?._deleteTexture(name)
                throw failure
            } finally {
                if (manager != null) glBindTexture(GL_TEXTURE_2D_ARRAY, previous)
            }
        }
    }

    fun supported(): Boolean {
        val caps = GL.getCapabilities()
        return caps.OpenGL43 || (caps.GL_ARB_copy_image && caps.GL_ARB_texture_storage)
    }

    fun create(device: GpuDeviceBackend, sources: List<GpuTextureView>, resources: GpuResources): GpuTextureView {
        require(supported() && sources.size <= glGetInteger(GL_MAX_ARRAY_TEXTURE_LAYERS))
        val images = sources.map { source ->
            require(source is GlTextureView && (source as OwnedView).belongsTo(device) && glIsTexture(source.glId()))
            source
        }
        val first = images.first()
        val levels = first.mipLevels()
        return resources.allocate {
            val allocation = Allocation(sources.size, levels)
            val texture = resources.track(allocation.allocate(device, first.getWidth(0), first.getHeight(0)))
            val view = resources.track(device.createTextureView(texture, 0, levels)) as GlTextureView
            for ((layer, source) in images.withIndex()) {
                for (level in 0 until levels) {
                    glCopyImageSubData(source.glId(), GL_TEXTURE_2D, level, 0, 0, 0,
                        view.glId(), GL_TEXTURE_2D_ARRAY, level, 0, 0, layer,
                        maxOf(1, texture.getWidth(level)), maxOf(1, texture.getHeight(level)), 1)
                }
            }
            val error = glGetError()
            check(error == GL_NO_ERROR) { "Failed to copy texture array (OpenGL error $error)" }
            view
        }
    }
}
