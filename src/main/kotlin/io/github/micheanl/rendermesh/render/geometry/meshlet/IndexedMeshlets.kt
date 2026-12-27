package io.github.micheanl.rendermesh.render.geometry.meshlet

import io.github.micheanl.rendermesh.Model
import io.github.micheanl.rendermesh.ffm.Geometry
import java.lang.foreign.Arena
import java.lang.foreign.ValueLayout.JAVA_INT
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN

internal class IndexedMeshlets(model: Model, arena: Arena, limit: Int) {
    val partStarts = IntArray(model.parts.size + 1)
    var clusteredIndices = 0
        private set
    val data = pack(model, arena, limit)

    private fun pack(model: Model, arena: Arena, limit: Int): ByteBuffer? {
        val mesh = model.mesh
        if (mesh.triangleCount > limit) return null
        val starts = partStarts.size + 2L
        val table = model.parts.sumOf { Math.ceilDiv(it.indexCount, MAX_VERTICES - 2).toLong() }
        val payload = minOf(mesh.triangleCount * 4L + table * HEADER_WORDS, limit.toLong())
        val words = starts + table + payload
        if (words > Int.MAX_VALUE / Int.SIZE_BYTES) return null
        val buffer = arena.allocate(words * Int.SIZE_BYTES, 16)
        val cluster = model.skeleton == null && mesh.vertexCount < mesh.indexCount / 2
        val bytes = Geometry.meshlets(arena, mesh, model.parts, cluster, buffer)
        if (bytes == 0 || bytes / Int.SIZE_BYTES > limit) return null
        val offset = starts + buffer.getAtIndex(JAVA_INT, 0)
        clusteredIndices = buffer.getAtIndex(JAVA_INT, 1)
        buffer.asByteBuffer().order(LITTLE_ENDIAN).asIntBuffer().get(2, partStarts)
        return buffer.asSlice(offset * Int.SIZE_BYTES, bytes.toLong()).asByteBuffer().order(LITTLE_ENDIAN)
    }

    companion object {
        const val MAX_VERTICES = 64
        const val MAX_TRIANGLES = 96
        private const val HEADER_WORDS = 7
    }
}
