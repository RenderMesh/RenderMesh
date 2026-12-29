package io.github.micheanl.rendermesh.render.texture

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.GpuFormat
import com.mojang.renderpearl.api.textures.GpuTexture
import com.mojang.renderpearl.api.textures.GpuTextureView
import com.mojang.renderpearl.backend.api.GpuDeviceBackend
import com.mojang.renderpearl.backend.vulkan.VulkanDevice
import io.github.micheanl.rendermesh.mixins.frontend.DeviceAccess
import io.github.micheanl.rendermesh.render.backend.opengl.GlTextureArray
import io.github.micheanl.rendermesh.render.backend.vulkan.VulkanTextureArray
import io.github.micheanl.rendermesh.render.resource.GpuResources

class TextureArray private constructor(val view: GpuTextureView, private val resources: GpuResources) : AutoCloseable {
    override fun close() = resources.close()

    companion object {
        const val MAX_LAYERS = 256

        private fun backend(): GpuDeviceBackend? {
            if (!RenderSystem.isOnRenderThread()) return null
            val device = RenderSystem.tryGetDevice() ?: return null
            val backend = (device as? DeviceAccess)?.renderBackend() ?: return null
            return backend.takeIf { it is VulkanDevice || device.deviceInfo.backendName() == "OpenGL" && GlTextureArray.supported() }
        }

        @JvmStatic
        fun isSupported() = backend() != null

        @JvmStatic
        fun copyOf(sources: List<GpuTextureView>): TextureArray? {
            RenderSystem.assertOnRenderThread()
            val device = backend() ?: return null
            require(sources.size in 1..MAX_LAYERS)
            val first = sources.first()
            for (view in sources) {
                val texture = view.texture()
                require(!texture.isClosed && !view.isClosed)
                require(texture.format == GpuFormat.RGBA8_UNORM && texture.depthOrLayers == 1)
                require(texture.usage() and GpuTexture.USAGE_COPY_SRC != 0)
                require(view.baseMipLevel() == 0 && view.mipLevels() == first.mipLevels() && view.mipLevels() == texture.mipLevels)
                require(view.getWidth(0) == first.getWidth(0) && view.getHeight(0) == first.getHeight(0))
            }
            val resources = GpuResources()
            val view = if (device is VulkanDevice) VulkanTextureArray.create(device, sources, resources)
                else GlTextureArray.create(device, sources, resources)
            return TextureArray(view, resources)
        }
    }
}
