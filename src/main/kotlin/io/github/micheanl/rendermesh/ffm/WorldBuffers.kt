package io.github.micheanl.rendermesh.ffm

import java.lang.foreign.MemorySegment
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN

internal class WorldBuffers {
    private val buffers = Array(4) { ByteBuffer.allocateDirect(0) }

    fun buffer(slot: Int, bytes: Int): ByteBuffer {
        if (buffers[slot].capacity() < bytes) buffers[slot] = ByteBuffer.allocateDirect(bytes).order(LITTLE_ENDIAN)
        return buffers[slot].clear().limit(bytes)
    }

    companion object {
        private val scratch = ThreadLocal.withInitial(::WorldBuffers)
        fun current(): WorldBuffers = scratch.get()
    }
}

internal class WorldKernel(name: String) {
    private val kernel = Kernel(name)

    operator fun invoke(a: ByteBuffer?, b: ByteBuffer?, frame: ByteBuffer?, out: ByteBuffer): ByteBuffer {
        fun view(buffer: ByteBuffer?) = if (buffer == null) MemorySegment.NULL else MemorySegment.ofBuffer(buffer.rewind())
        val bytes = kernel.invoke(view(a), view(b), view(frame), view(out))
        return out.limit(Math.toIntExact(bytes))
    }
}
