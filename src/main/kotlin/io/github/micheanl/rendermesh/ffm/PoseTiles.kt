package io.github.micheanl.rendermesh.ffm

import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.JAVA_INT

internal class PoseTiles(vertices: Int, columns: Int, layers: Int, limit: Int) : AutoCloseable {
    private var arena = Arena.ofConfined()
    private var layout = arena.allocate(12, 4)
    private val settings = Arena.ofAuto().allocateFrom(JAVA_INT, vertices, columns, layers, limit, 0)
    var capacity = 0
        private set
    val rows get() = layout.getAtIndex(JAVA_INT, 0)
    val width get() = layout.getAtIndex(JAVA_INT, 1)
    val height get() = layout.getAtIndex(JAVA_INT, 2)

    fun slot(index: Int) = layout.getAtIndex(JAVA_INT, index + 3L)

    fun prepare(plan: InstancePlan, first: Int, count: Int): Boolean {
        val bytes = 12L + count * 4L
        if (bytes > layout.byteSize()) {
            val next = Arena.ofConfined()
            layout = next.allocate(maxOf(bytes, layout.byteSize() * 2), 4)
            arena.close()
            arena = next
        }
        settings.setAtIndex(JAVA_INT, 4, capacity)
        val size = atlas.invoke(plan.commands(first, count), settings, MemorySegment.NULL, layout)
        if (size == 0L) return false
        capacity = Math.toIntExact(size)
        return true
    }

    override fun close() = arena.close()

    private companion object {
        val atlas = Kernel("plan_pose_atlas")
    }
}
