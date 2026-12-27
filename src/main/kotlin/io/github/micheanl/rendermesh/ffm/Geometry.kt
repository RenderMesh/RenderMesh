package io.github.micheanl.rendermesh.ffm

import io.github.micheanl.rendermesh.geometry.Mesh
import io.github.micheanl.rendermesh.geometry.MeshPart
import io.github.micheanl.rendermesh.material.AlphaMode
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.JAVA_FLOAT
import java.lang.foreign.ValueLayout.JAVA_INT
import java.nio.ByteBuffer
import java.nio.IntBuffer

internal object Geometry {
    private val reorder = Kernel("optimize_indices")
    private val compact = Kernel("pack_vertices")
    private val narrow = Kernel("narrow_indices")
    private val tessellate = Kernel("tessellate_polygon")
    private val sequence = Kernel("write_indices")
    private val meshlets = Kernel("pack_meshlets")
    private val bakeMorphs = StreamKernel("bake_morph_channels", 4, 5)

    fun morphs(
        ends: List<Int>, offsets: ByteBuffer, vectors: ByteBuffer?, colors: ByteBuffer?, ranges: ByteBuffer,
        target: ByteBuffer, directions: ByteBuffer?, attributes: ByteBuffer?, radii: FloatArray,
    ) = Arena.ofConfined().use { arena ->
        val stops = arena.allocate(ends.size * 4L, 4)
        for (i in ends.indices) stops.setAtIndex(JAVA_INT, i.toLong(), ends[i])
        val bounds = arena.allocate(radii.size * 4L, 4)
        val written = bakeMorphs.invoke(arrayOf(
            stops, MemorySegment.ofBuffer(offsets), vectors.segment(), colors.segment(),
            MemorySegment.ofBuffer(ranges), MemorySegment.ofBuffer(target), directions.segment(), attributes.segment(), bounds,
        ))
        target.position(Math.toIntExact(written))
        directions?.position(target.position())
        attributes?.position(target.position())
        MemorySegment.copy(bounds, JAVA_FLOAT, 0, radii, 0, radii.size)
    }

    fun narrowIndices(source: ByteBuffer, output: ByteBuffer) {
        val bytes = narrow.invoke(source.segment(), MemorySegment.NULL, MemorySegment.NULL, output.segment())
        output.position(Math.toIntExact(bytes))
    }

    fun polygon(
        vertices: ByteBuffer, ids: IntArray, size: Int, target: ByteBuffer,
    ): Int = Arena.ofConfined().use { arena ->
        val face = arena.allocate(size * 4L, 4)
        MemorySegment.copy(ids, 0, face, JAVA_INT, 0, size)
        Math.toIntExact(tessellate.invoke(vertices.duplicate().flip().segment(), face, MemorySegment.NULL, target.segment()))
    }

    fun sequence(target: ByteBuffer, first: Int, count: Int, width: Int) {
        if (count == 0) return
        val size = Math.multiplyExact(count, width)
        val output = MemorySegment.ofBuffer(target).asSlice(0, size.toLong())
        Arena.ofConfined().use { arena ->
            val header = arena.allocateFrom(JAVA_INT, first, width)
            check(sequence.invoke(MemorySegment.NULL, MemorySegment.NULL, header, output) == size.toLong())
        }
        target.position(target.position() + size)
    }

    private fun Arena.ranges(parts: List<MeshPart>, cluster: Boolean): MemorySegment {
        val ranges = allocate(parts.size * 12L, 4L)
        for (index in parts.indices) {
            val part = parts[index]
            val base = index * 12L
            ranges.set(JAVA_INT, base, part.firstIndex)
            ranges.set(JAVA_INT, base + 4, part.indexCount)
            ranges.set(JAVA_INT, base + 8, if (cluster && part.material.alphaMode == AlphaMode.OPAQUE) 1 else 0)
        }
        return ranges
    }

    fun meshlets(arena: Arena, mesh: Mesh, parts: List<MeshPart>, cluster: Boolean, target: MemorySegment): Int {
        val size = meshlets.invoke(
            MemorySegment.ofBuffer(mesh.vertices), MemorySegment.ofBuffer(mesh.indices), arena.ranges(parts, cluster), target,
        )
        return Math.toIntExact(size)
    }

    fun indices(source: ByteBuffer, output: ByteBuffer, vertices: Int, parts: List<MeshPart>) {
        Arena.ofConfined().use { arena ->
            val ranges = arena.ranges(parts, true)
            val size = reorder.invoke(MemorySegment.ofBuffer(source), ranges, arena.allocateFrom(JAVA_INT, vertices), MemorySegment.ofBuffer(output))
            check(size == output.remaining().toLong())
        }
    }

    fun compact(vertices: ByteBuffer, order: IntBuffer?, target: MemorySegment) {
        val offsets = if (order == null) MemorySegment.NULL else MemorySegment.ofBuffer(order)
        check(compact.invoke(MemorySegment.ofBuffer(vertices), offsets, MemorySegment.NULL, target) == target.byteSize())
    }
}
