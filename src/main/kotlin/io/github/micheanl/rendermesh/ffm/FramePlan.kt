package io.github.micheanl.rendermesh.ffm

import io.github.micheanl.rendermesh.internal.storage.NativeBuffer
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN

internal class FramePlan(private val kernel: Kernel, parameters: Int, state: Int) : AutoCloseable {
    private val arena = Arena.ofConfined()
    private val options = arena.allocate(parameters.toLong(), 16)
    private val metadata = arena.allocate(state.toLong(), 16)
    val frame: ByteBuffer = options.asByteBuffer().order(LITTLE_ENDIAN)
    val result: ByteBuffer = metadata.asByteBuffer().order(LITTLE_ENDIAN)
    private val source = NativeBuffer()
    private val destination = NativeBuffer()

    fun begin(count: Int, stride: Int): ByteBuffer {
        frame.clear()
        source.data.clear()
        return source.reserve(maxOf(16, Math.multiplyExact(count, stride)))
    }

    fun execute(): ByteBuffer {
        return kernel.generate(source.data.flip().segment(), options, metadata, destination)
    }

    override fun close() {
        source.use { destination.use { arena.close() } }
    }
}

internal fun Kernel.generate(
    source: MemorySegment, parameters: MemorySegment, state: MemorySegment, destination: NativeBuffer,
): ByteBuffer {
    val output = destination.data.clear()
    val current = if (output.isDirect) output.segment() else MemorySegment.NULL
    val size = Math.toIntExact(invoke(source, parameters, state, current))
    if (size <= output.capacity()) return output.limit(size)
    val next = destination.reserve(size)
    val used = Math.toIntExact(invoke(source, parameters, state, next.segment()))
    check(used in 0..size)
    return next.limit(used)
}
