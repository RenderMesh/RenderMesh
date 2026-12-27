package io.github.micheanl.rendermesh.render.geometry.meshlet

import io.github.micheanl.rendermesh.Model
import io.github.micheanl.rendermesh.geometry.Mesh
import io.github.micheanl.rendermesh.geometry.MeshPart
import io.github.micheanl.rendermesh.material.AlphaMode
import java.lang.foreign.Arena
import java.lang.foreign.ValueLayout.JAVA_INT
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.IntBuffer

internal object SpatialTriangleOrder {
    private const val MAX_DIRECT_TRIANGLES = 1 shl 16
    private const val SAMPLES = 8
    private const val AXIS_BITS = 8
    private const val CELLS = 1 shl AXIS_BITS
    private const val RADIX_BITS = AXIS_BITS * 3 / 2
    private const val RADIX = 1 shl RADIX_BITS
    private const val STRIDE = Mesh.VERTEX_STRIDE
    private const val MORTON_X_MASK = 0x249249
    private val spread = IntArray(CELLS) { Integer.expand(it, MORTON_X_MASK) }

    fun build(model: Model, arena: Arena, meshShader: Boolean): IntBuffer? {
        if (!model.mesh.sequentialIndices || model.skeleton != null || model.morphs.isNotEmpty() || model.mesh.bounds.radius <= 0f) return null
        if (!meshShader && model.mesh.triangleCount > MAX_DIRECT_TRIANGLES) return null
        val source = model.mesh.vertices
        val parts = model.parts.filter {
            it.material.alphaMode == AlphaMode.OPAQUE && it.material.surface == null && scattered(source, it)
        }
        if (parts.isEmpty()) return null
        fun buffer(length: Int) =
            arena.allocate(JAVA_INT, length.toLong()).asByteBuffer().order(ByteOrder.nativeOrder()).asIntBuffer()
        val order = buffer(model.mesh.triangleCount)
        val capacity = parts.maxOf { it.indexCount / 3 }
        val keys = buffer(capacity)
        val positions = SharedPositionOrder(source, arena, keys)
        val temporary = buffer(capacity)
        val low = IntArray(RADIX)
        val high = IntArray(RADIX)
        val bounds = model.mesh.bounds
        val scale = CELLS / (6f * bounds.radius)
        fun coordinate(start: Int, center: Float): Int {
            val sum = (source.getFloat(start) - center) + (source.getFloat(start + STRIDE) - center) +
                (source.getFloat(start + STRIDE * 2) - center)
            val cell = (sum * scale + CELLS / 2).toInt()
            return spread[cell.coerceIn(0, CELLS - 1)]
        }
        for (i in 0 until order.capacity()) order.put(i, 3 * i)
        for ((firstIndex, indexCount) in parts) {
            val count = indexCount / 3
            low.fill(0)
            high.fill(0)
            for (i in 0 until count) {
                val first = firstIndex + i * 3
                val start = first * STRIDE
                val x = coordinate(start, bounds.x)
                val xy = x xor coordinate(start + 4, bounds.y)
                val xyz = xy xor coordinate(start + 8, bounds.z)
                val grayOrder = (x shl 2) or (xy shl 1) or xyz
                val key = positions.constrain(firstIndex, first, grayOrder)
                keys.put(i, key)
                ++low[key and (RADIX - 1)]
                ++high[key ushr RADIX_BITS]
            }
            for (i in 1 until RADIX) {
                low[i] += low[i - 1]
                high[i] += high[i - 1]
            }
            for (i in count - 1 downTo 0) temporary.put(--low[keys.get(i) and (RADIX - 1)], i)
            for (i in count - 1 downTo 0) {
                val id = temporary.get(i)
                val slot = --high[keys.get(id) ushr RADIX_BITS]
                order.put(firstIndex / 3 + slot, firstIndex + id * 3)
            }
        }
        return order
    }

    private fun scattered(source: ByteBuffer, part: MeshPart): Boolean {
        if (part.indexCount < SAMPLES * SequentialMeshlets.MAX_VERTICES) return false
        val step = part.indexCount / (SAMPLES * 3) * 3
        val table = FaceVertexTable()
        var distinct = 0
        for (sample in 0 until SAMPLES) {
            val first = part.firstIndex + sample * step
            table.clear()
            for (i in 0 until SequentialMeshlets.MAX_VERTICES) {
                val start = (first + i) * STRIDE
                table.index(source.getLong(start), source.getInt(start + 8), i)
            }
            distinct += table.size
        }
        return distinct > SAMPLES * SequentialMeshlets.MAX_TRIANGLES * 2
    }
}
