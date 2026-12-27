package io.github.micheanl.rendermesh.ffm

import io.github.micheanl.rendermesh.ModelBuilder
import io.github.micheanl.rendermesh.geometry.Topology
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.JAVA_INT
import java.nio.ByteBuffer
import java.nio.IntBuffer

internal object ColladaStreams {
    private val primitive = StreamKernel("collada_primitive", 7, 3)
    private val bind = StreamKernel("collada_binding", 5)
    private val expand = StreamKernel("collada_weights", 3, 2)

    fun geometry(
        mesh: ModelBuilder, kind: Topology, capacity: Int, elements: Int, header: ByteBuffer,
        faces: MemorySegment, counts: IntBuffer?, sources: Array<MemorySegment>, mapping: MemorySegment,
    ) {
        val aligned = mesh.vertexCount == mesh.indexCount
        mesh.generatedGeometry(capacity, kind, elements, { aligned && mapping.get(JAVA_INT, 0) and 2 != 0 }) { vertices, indices ->
            primitive.invoke(arrayOf(
                header.segment(), faces, counts?.let(MemorySegment::ofBuffer) ?: MemorySegment.NULL,
                sources[0], sources[1], sources[2], sources[3], vertices.segment(), indices.segment(), mapping,
            ))
        }
    }

    fun binding(
        arena: Arena, counts: IntBuffer, indices: IntBuffer, joints: IntArray, values: MemorySegment,
        layout: IntArray, register: () -> Unit,
    ): MemorySegment = Arena.ofConfined().use { scratch ->
        val slots = 2L + counts.remaining() * 5L + indices.remaining() / layout.first()
        val table = arena.allocate(slots * 4L, 4)
        val result = bind.invoke(arrayOf(
            scratch.allocateFrom(JAVA_INT, *layout), MemorySegment.ofBuffer(counts), MemorySegment.ofBuffer(indices),
            scratch.allocateFrom(JAVA_INT, *joints), values, table,
        ))
        if (result != 0L) register()
        table
    }

    fun weights(mesh: ModelBuilder, first: Int, table: MemorySegment, points: IntBuffer) {
        val limit = table.getAtIndex(JAVA_INT, 1)
        if (limit == 0 || !points.hasRemaining()) return
        Arena.ofConfined().use { arena ->
            val layout = arena.allocateFrom(JAVA_INT, first)
            val streams = arrayOf(table, MemorySegment.ofBuffer(points), layout, MemorySegment.NULL, MemorySegment.NULL)
            val bytes = expand.invoke(streams).toInt()
            mesh.weightBlock(first, points.remaining(), limit - 1, bytes) { weights, extra ->
                streams[3] = weights.segment()
                streams[4] = extra.segment()
                expand.invoke(streams)
            }
        }
    }
}
