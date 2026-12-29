package io.github.micheanl.rendermesh.render.material

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.buffers.GpuBuffer
import com.mojang.renderpearl.api.buffers.GpuBufferSlice
import io.github.micheanl.rendermesh.render.resource.GpuResources
import java.nio.ByteBuffer

internal class AnimatedUniforms(private val resources: GpuResources) {
    private val slots = ArrayList<GpuBuffer>()
    private var cursor = 0

    fun rewind() {
        cursor = 0
    }

    fun upload(data: ByteBuffer): GpuBufferSlice {
        val device = RenderSystem.getDevice()
        val size = data.remaining().toLong()
        if (cursor == slots.size) {
            val usage = GpuBuffer.USAGE_UNIFORM or GpuBuffer.USAGE_COPY_DST
            slots.add(resources.track(device.createBuffer({ "Animated surface" }, usage, GpuSurface.MAX_BYTES.toLong())))
        }
        val slice = slots[cursor++].slice(0L, size)
        device.createCommandEncoder().writeToBuffer(slice, data)
        return slice
    }
}
