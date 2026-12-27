package io.github.micheanl.rendermesh.ffm

import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN

internal object NumericArrays {
    private val floats = Kernel("collada_floats")
    private val indices = Kernel("collada_indices")

    fun floats(arena: Arena, text: String, count: Int) = decode(arena, text, count, floats).asFloatBuffer()

    fun indexCount(input: MemorySegment) =
        Math.toIntExact(indices.invoke(input, MemorySegment.NULL, MemorySegment.NULL, MemorySegment.NULL))

    fun indices(arena: Arena, text: String) = decode(arena, text, 0, indices).asIntBuffer()

    private fun decode(arena: Arena, text: String, count: Int, kernel: Kernel): ByteBuffer =
        Arena.ofConfined().use { scratch ->
            val bytes = scratch.allocateFrom(text)
            val input = bytes.asSlice(0, bytes.byteSize() - 1)
            fun parse(target: MemorySegment) =
                Math.toIntExact(kernel.invoke(input, MemorySegment.NULL, MemorySegment.NULL, target))

            val capacity = count.coerceIn(0, Math.ceilDiv(text.length, 2))
            var target = if (capacity == 0) MemorySegment.NULL else arena.allocate(capacity * 4L, 4)
            val size = parse(target)
            if (size > capacity) {
                target = arena.allocate(size * 4L, 4)
                check(parse(target) == size)
            }
            target.asSlice(0, size * 4L).asByteBuffer().order(LITTLE_ENDIAN)
        }
}
