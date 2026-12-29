package io.github.micheanl.rendermesh.render.backend.vulkan

import com.mojang.renderpearl.api.GpuFormat
import com.mojang.renderpearl.api.textures.GpuTexture
import com.mojang.renderpearl.api.textures.GpuTextureView
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder
import com.mojang.renderpearl.backend.vulkan.VulkanDevice
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTexture
import io.github.micheanl.rendermesh.mixins.vulkan.ComputeAccess
import io.github.micheanl.rendermesh.mixins.vulkan.VulkanTextureAccess
import io.github.micheanl.rendermesh.render.resource.GpuResources
import org.lwjgl.system.MemoryStack
import org.lwjgl.vulkan.VK12.VK_IMAGE_ASPECT_COLOR_BIT
import org.lwjgl.vulkan.VK12.VK_IMAGE_LAYOUT_GENERAL
import org.lwjgl.vulkan.VK12.vkCmdCopyImage
import org.lwjgl.vulkan.VkImageCopy

internal class VulkanTextureArray private constructor(device: VulkanDevice, source: GpuTextureView, layers: Int) :
    VulkanGpuTexture(
        device, GpuTexture.USAGE_COPY_DST or GpuTexture.USAGE_TEXTURE_BINDING, "Material layers",
        GpuFormat.RGBA8_UNORM, source.getWidth(0), source.getHeight(0), layers, source.mipLevels(),
    ) {
    companion object {
        fun create(device: VulkanDevice, sources: List<GpuTextureView>, resources: GpuResources): GpuTextureView {
            val first = sources.first()
            val images = sources.map { view ->
                val texture = view.texture()
                require(texture is VulkanGpuTexture && (texture as VulkanTextureAccess).renderDevice() === device)
                texture
            }
            return resources.allocate {
                val target = resources.track(VulkanTextureArray(device, first, images.size))
                val commands = (device.createCommandEncoder() as ComputeAccess).computeCommands()
                MemoryStack.stackPush().use { stack ->
                    val copies = VkImageCopy.calloc(target.mipLevels, stack)
                    for (level in 0 until target.mipLevels) {
                        val copy = copies[level]
                        copy.srcSubresource().set(VK_IMAGE_ASPECT_COLOR_BIT, level, 0, 1)
                        copy.dstSubresource().set(VK_IMAGE_ASPECT_COLOR_BIT, level, 0, 1)
                        copy.extent().set(maxOf(1, target.getWidth(level)), maxOf(1, target.getHeight(level)), 1)
                    }
                    VulkanCommandEncoder.memoryBarrier(commands, stack)
                    for ((layer, image) in images.withIndex()) {
                        for (level in 0 until target.mipLevels) copies[level].dstSubresource().baseArrayLayer(layer)
                        vkCmdCopyImage(commands, image.vkImage(), VK_IMAGE_LAYOUT_GENERAL,
                            target.vkImage(), VK_IMAGE_LAYOUT_GENERAL, copies)
                    }
                    VulkanCommandEncoder.memoryBarrier(commands, stack)
                }
                resources.track(device.createTextureView(target, 0, target.mipLevels))
            }
        }
    }
}
