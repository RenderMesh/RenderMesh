package io.github.micheanl.rendermesh.ffm

import java.io.DataInputStream
import java.io.DataOutputStream
import java.lang.foreign.MemorySegment

internal class MotionCheckpoint(name: String) {
    private val kernel = Kernel(name, true)

    fun transfer(
        header: MemorySegment, state: MemorySegment, input: DataInputStream?, output: DataOutputStream?,
    ) {
        val size = Math.toIntExact(kernel.invoke(header, MemorySegment.NULL, state, MemorySegment.NULL))
        require(size in 1..MAX_BYTES)
        val bytes = ByteArray(size)
        val scratch = WorldBuffers.current().buffer(0, size)
        val buffer = MemorySegment.ofBuffer(scratch)
        if (input == null) {
            check(kernel.invoke(header, MemorySegment.NULL, state, buffer) == size.toLong())
            checkNotNull(output).writeInt(size)
            scratch.get(bytes)
            output.write(bytes)
        } else {
            require(input.readInt() == size) { "Incompatible simulation topology" }
            input.readFully(bytes)
            scratch.put(bytes)
            kernel.invoke(header, buffer, state, MemorySegment.NULL)
        }
    }

    private companion object {
        const val MAX_BYTES = 4 shl 20
    }
}
