package io.github.micheanl.rendermesh.ffm

import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.MemoryLayout
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.lang.invoke.MethodHandle
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodType

internal class BufferLayout(val inputs: Int, val outputs: Int) {
    init {
        require(inputs > 0 && outputs > 0)
        Math.multiplyExact(Math.addExact(inputs, outputs), 2)
    }

    val size: Int get() = inputs + outputs

    fun descriptor(): FunctionDescriptor = FunctionDescriptor.of(
        JAVA_LONG, *Array<MemoryLayout>(size * 2) { if (it % 2 == 0) ADDRESS else JAVA_LONG },
    )

    fun spread(target: MethodHandle): MethodHandle {
        val parameters = List(size * 2) { if (it < size) MemorySegment::class.java else java.lang.Long.TYPE }
        val type = MethodType.methodType(java.lang.Long.TYPE, parameters)
        val order = IntArray(size * 2) { it / 2 + it % 2 * size }
        return MethodHandles.permuteArguments(target, type, *order)
            .asSpreader(LongArray::class.java, size)
            .asSpreader(0, Array<MemorySegment>::class.java, size)
    }
}
