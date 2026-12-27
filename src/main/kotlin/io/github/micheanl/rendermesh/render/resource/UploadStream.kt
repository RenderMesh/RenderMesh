package io.github.micheanl.rendermesh.render.resource

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.buffers.GpuBuffer
import java.nio.ByteBuffer
import net.minecraft.client.renderer.MappableRingBuffer

internal class UploadStream private constructor(private val label: String, private val usage: Int) : AutoCloseable {
    private var ring: MappableRingBuffer? = null
    private var capacity = 0
    val current: GpuBuffer get() = checkNotNull(ring).currentBuffer()

    fun upload(data: ByteBuffer) {
        val bytes = data.remaining()
        require(bytes > 0 && bytes % 16 == 0)
        if (bytes > capacity) {
            val limit = if (usage == GpuBuffer.USAGE_VERTEX) Int.MAX_VALUE.toLong()
            else RenderSystem.getDevice().deviceInfo.limits().maxTexelBufferElements().toLong() * 16L
            val size = maxOf(bytes.toLong(), capacity * 2L).coerceAtMost(minOf(limit, 0x7ffffff0L))
            require(bytes <= size)
            val next = MappableRingBuffer({ label }, usage or GpuBuffer.USAGE_MAP_WRITE, size.toInt())
            val old = ring
            ring = next
            capacity = size.toInt()
            old?.close()
        } else {
            checkNotNull(ring).rotate()
        }
        current.map(false, true).use { it.data().put(data) }
    }

    override fun close() {
        val previous = ring
        ring = null
        capacity = 0
        previous?.close()
    }

    companion object {
        fun vertices(label: String) = UploadStream(label, GpuBuffer.USAGE_VERTEX)
        fun texels(label: String) = UploadStream(label, GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER)
    }
}
