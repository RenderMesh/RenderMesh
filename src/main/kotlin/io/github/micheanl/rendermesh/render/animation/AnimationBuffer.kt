package io.github.micheanl.rendermesh.render.animation

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.buffers.GpuBuffer
import io.github.micheanl.rendermesh.render.resource.GpuResources
import java.lang.foreign.Arena
import java.nio.ByteBuffer
import net.minecraft.client.renderer.MappableRingBuffer

internal class AnimationBuffer(resources: GpuResources, label: String, bytes: Int) {
    private val mapped: MappableRingBuffer?
    private val staging: ByteBuffer?
    private val buffers: Array<GpuBuffer>
    private var slot = 0

    init {
        val device = RenderSystem.getDevice()
        val usage = GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER
        if (device.deviceInfo.backendName() == "OpenGL") {
            mapped = null
            staging = resources.track(Arena.ofConfined()).allocate(bytes.toLong(), 16).asByteBuffer()
            buffers = Array(3) {
                resources.track(device.createBuffer({ label }, usage or GpuBuffer.USAGE_COPY_DST, bytes.toLong()))
            }
        } else {
            mapped = resources.track(MappableRingBuffer({ label }, usage or GpuBuffer.USAGE_MAP_WRITE, bytes))
            staging = null
            buffers = emptyArray()
        }
    }

    val current: GpuBuffer get() = mapped?.currentBuffer() ?: buffers[slot]

    inline fun upload(write: (ByteBuffer) -> Unit) {
        if (mapped != null) {
            mapped.rotate()
            current.map(false, true).use { write(it.data()) }
        } else {
            val data = checkNotNull(staging).clear()
            write(data)
            slot = (slot + 1) % buffers.size
            RenderSystem.getDevice().createCommandEncoder().writeToBuffer(current.slice(), data.clear())
        }
    }
}
