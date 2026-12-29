package io.github.micheanl.rendermesh.render.backend.compute

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.buffers.GpuBuffer
import com.mojang.renderpearl.backend.vulkan.VulkanDevice
import io.github.micheanl.rendermesh.mixins.frontend.DeviceAccess
import java.nio.ByteBuffer
import java.util.function.Supplier

internal object PhysicsStorage : Supplier<String> {
    override fun get() = "Physics storage"
}

internal interface ComputeProgram : AutoCloseable {
    val limit: Long
    fun allocate(size: Long): ComputeBuffer
    fun begin()
    fun end()

    companion object {
        fun create(source: String): ComputeProgram? {
            if (!RenderSystem.isOnRenderThread()) return null
            val device = RenderSystem.tryGetDevice() ?: return null
            val backend = (device as? DeviceAccess)?.renderBackend() ?: return null
            return when {
                backend is VulkanDevice -> VulkanCompute.create(backend, source)
                device.deviceInfo.backendName() == "OpenGL" -> GlCompute.create(source)
                else -> null
            }
        }
    }
}

internal interface ComputeBuffer : AutoCloseable {
    val buffer: GpuBuffer
    fun execute(commands: ByteBuffer, instances: Int = 1)
}
