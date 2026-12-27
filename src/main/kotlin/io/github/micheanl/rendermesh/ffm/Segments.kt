package io.github.micheanl.rendermesh.ffm

import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.nio.ByteBuffer

internal fun ByteBuffer?.segment(): MemorySegment =
    if (this == null) MemorySegment.NULL else MemorySegment.ofBuffer(this)

internal fun Arena.copySegment(source: MemorySegment): MemorySegment = allocate(source.byteSize(), 16).copyFrom(source)

internal fun Arena.input(buffer: ByteBuffer): MemorySegment {
    val source = MemorySegment.ofBuffer(buffer)
    return if (source.isNative) source else copySegment(source)
}
