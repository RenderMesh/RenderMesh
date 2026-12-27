package io.github.micheanl.rendermesh.render.geometry.meshlet

import io.github.micheanl.rendermesh.Model
import io.github.micheanl.rendermesh.geometry.Mesh
import java.lang.foreign.Arena
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import org.joml.Vector3f

internal class SequentialMeshlets(private val model: Model, allowSharing: Boolean, limit: Int) {
    val partStarts = IntArray(model.parts.size + 1)

    init {
        for (i in model.parts.indices) {
            partStarts[i + 1] = partStarts[i] + Math.ceilDiv(model.parts[i].indexCount, MAX_VERTICES)
        }
    }

    val shared = allowSharing && partStarts.last() <= limit / FACE_TEXELS && hasFaceNormals()
    private val stride = if (shared) FACE_TEXELS else HEADER_TEXELS
    val texels = partStarts.last() * stride

    private fun hasFaceNormals(): Boolean {
        val vertices = model.mesh.vertices
        val end = model.mesh.indexCount * Mesh.VERTEX_STRIDE
        for (i in Mesh.NORMAL_OFFSET until end step 3 * Mesh.VERTEX_STRIDE) {
            val normal = vertices.getInt(i)
            if (vertices.getInt(i + Mesh.VERTEX_STRIDE) != normal ||
                vertices.getInt(i + 2 * Mesh.VERTEX_STRIDE) != normal) return false
        }
        return true
    }

    fun pack(arena: Arena, source: ByteBuffer, vertexStride: Int): ByteBuffer {
        val out = arena.allocate(texels * TEXEL_BYTES.toLong(), TEXEL_BYTES.toLong()).asByteBuffer().order(LITTLE_ENDIAN)
        val table = if (shared) FaceVertexTable() else null
        val low = Vector3f()
        val high = Vector3f()
        val point = Vector3f()
        for ((firstIndex, indexCount) in model.parts) {
            val limit = firstIndex + indexCount
            for (first in firstIndex until limit step MAX_VERTICES) {
                val end = minOf(limit, first + MAX_VERTICES)
                val offset = out.position()
                low.set(Float.POSITIVE_INFINITY)
                high.set(Float.NEGATIVE_INFINITY)
                table?.clear()
                out.position(offset + HEADER_TEXELS * TEXEL_BYTES)
                for (id in first until end) {
                    val address = id * vertexStride
                    val xy = source.getLong(address)
                    val z = source.getInt(address + 8)
                    point.set(Float.fromBits(xy.toInt()), Float.fromBits((xy ushr 32).toInt()), Float.fromBits(z))
                    low.min(point)
                    high.max(point)
                    if (table != null) {
                        val corner = id - first
                        out.put(table.index(xy, z, corner))
                        if (corner % 3 == 2) out.put(0).putInt(source.getInt(address + vertexStride - Int.SIZE_BYTES))
                    }
                }
                if (table != null) out.put(offset + SOURCE_TEXEL * TEXEL_BYTES, table.sources, 0, table.size)
                low.add(high, point).mul(0.5f).get(offset, out)
                high.sub(low, point).mul(0.5f).get(offset + TEXEL_BYTES, out)
                out.putInt(offset + 12, first)
                out.putInt(offset + 28, ((table?.size ?: 0) shl 8) or ((end - first) / 3))
                out.position(offset + stride * TEXEL_BYTES)
            }
        }
        return out.flip()
    }

    companion object {
        const val MAX_TRIANGLES = 32
        const val MAX_VERTICES = MAX_TRIANGLES * 3
        private const val TEXEL_BYTES = 16
        private const val HEADER_TEXELS = 2
        const val SOURCE_TEXEL = HEADER_TEXELS + MAX_TRIANGLES / 2
        const val FACE_TEXELS = SOURCE_TEXEL + MAX_VERTICES / TEXEL_BYTES
    }
}
