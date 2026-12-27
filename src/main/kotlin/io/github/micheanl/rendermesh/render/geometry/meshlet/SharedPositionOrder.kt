package io.github.micheanl.rendermesh.render.geometry.meshlet

import io.github.micheanl.rendermesh.geometry.Mesh
import it.unimi.dsi.fastutil.HashCommon
import java.lang.foreign.Arena
import java.lang.foreign.ValueLayout.JAVA_INT
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.IntBuffer

internal class SharedPositionOrder(
    private val vertices: ByteBuffer, arena: Arena, private val keys: IntBuffer,
) {
    private val capacity = HashCommon.nextPowerOfTwo(4 * keys.capacity())
    private val latest = arena.allocate(JAVA_INT, capacity.toLong()).asByteBuffer().order(ByteOrder.nativeOrder()).asIntBuffer()

    private fun Float.positionBits() = if (this == 0f) 0 else toRawBits()

    fun constrain(partStart: Int, first: Int, code: Int): Int {
        var result = code
        for (vertex in first..first + 2) {
            val offset = vertex * Mesh.VERTEX_STRIDE
            val x = vertices.getFloat(offset)
            val y = vertices.getFloat(offset + 4)
            val z = vertices.getFloat(offset + 8)
            val hash = (x.positionBits() * 31 + y.positionBits()) * 31 + z.positionBits()
            var slot = HashCommon.mix(hash) and (capacity - 1)
            while (true) {
                val previous = latest.get(slot) - 1
                if (previous < partStart) break
                val address = previous * Mesh.VERTEX_STRIDE
                if (vertices.getFloat(address) == x && vertices.getFloat(address + 4) == y &&
                    vertices.getFloat(address + 8) == z) {
                    if (previous < first) result = maxOf(result, keys.get((previous - partStart) / 3))
                    break
                }
                slot = (slot + 1) and (capacity - 1)
            }
            latest.put(slot, vertex + 1)
        }
        return result
    }
}
