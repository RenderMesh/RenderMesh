package io.github.micheanl.rendermesh.ffm

import io.github.micheanl.rendermesh.geometry.MeshPart
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.util.BitSet

internal object DrawPlan {
    private val plan = Kernel("plan_draws")

    private fun prepare(input: MemorySegment, output: MemorySegment): Int =
        Math.toIntExact(plan.invoke(input, MemorySegment.NULL, MemorySegment.NULL, output))

    inline fun forEach(
        parts: List<MeshPart>, morphs: Array<BitSet>?, binding: (Int) -> Any,
        accept: (begin: Int, end: Int, indices: Int, depthIndices: Int) -> Unit,
    ) {
        if (parts.isEmpty()) return
        if (parts.size == 1) {
            val count = parts[0].indexCount
            accept(0, 1, count, count)
            return
        }
        Arena.ofConfined().use { arena ->
            val input = arena.allocate(parts.size * 28L, 4)
            val output = arena.allocate(parts.size * 16L, 4)
            val fields = input.asByteBuffer().order(LITTLE_ENDIAN)
            var previous: Any? = null
            for (i in parts.indices) {
                val part = parts[i]
                val material = part.material
                val current = binding(i)
                fields.putInt(part.firstIndex).putInt(part.indexCount).putInt(part.topology.arity)
                    .putInt(material.alphaMode.ordinal).putInt(if (material.hasTransmission) 1 else 0)
                    .putInt(if (current === previous) 1 else 0)
                    .putInt(if (morphs == null || i > 0 && morphs[i] == morphs[i - 1]) 1 else 0)
                previous = current
            }
            val count = prepare(input, output)
            val spans = output.asByteBuffer().order(LITTLE_ENDIAN)
            repeat(count) { accept(spans.int, spans.int, spans.int, spans.int) }
        }
    }
}
