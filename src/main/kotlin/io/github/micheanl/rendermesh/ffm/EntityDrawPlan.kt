package io.github.micheanl.rendermesh.ffm

import io.github.micheanl.rendermesh.geometry.MeshPart
import io.github.micheanl.rendermesh.material.AlphaMode
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.JAVA_INT
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.util.IdentityHashMap

internal object EntityDrawPlan {
    private val plan = Kernel("plan_entity_draws", true)

    fun prepare(
        parts: List<MeshPart>, indices: ByteBuffer, width: Int, binding: (Int) -> Any?,
        accept: (part: Int, first: Int, count: Int) -> Unit,
    ) {
        if (parts.size == 1) {
            accept(0, 0, parts[0].indexCount)
            return
        }
        Arena.ofConfined().use { arena ->
            val keys = IdentityHashMap<Any, Int>()
            val input = arena.allocate(parts.size * 8L, 4)
            val output = arena.allocate(parts.size * 12L, 4)
            val fields = input.asByteBuffer().order(LITTLE_ENDIAN)
            for (i in parts.indices) {
                val part = parts[i]
                val material = part.material
                val type = if (material.alphaMode == AlphaMode.OPAQUE && !material.hasTransmission) binding(i) else null
                fields.putInt(part.indexCount).putInt(if (type == null) -1 else keys.getOrPut(type) { i })
            }
            val count = plan.invoke(input, arena.allocateFrom(JAVA_INT, width), MemorySegment.ofBuffer(indices), output)
            val ranges = output.asByteBuffer().order(LITTLE_ENDIAN)
            repeat(Math.toIntExact(count)) { accept(ranges.int, ranges.int, ranges.int) }
        }
    }
}
