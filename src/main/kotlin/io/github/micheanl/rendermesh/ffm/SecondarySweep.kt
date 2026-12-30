package io.github.micheanl.rendermesh.ffm

import io.github.micheanl.rendermesh.collision.Aabb
import java.lang.foreign.MemorySegment
import org.joml.Vector3dc

internal class SecondarySweep(name: String) {
    private val sweep = Kernel(name, true)

    fun query(
        layout: MemorySegment, state: MemorySegment, seconds: Double, previous: Double, margin: Double,
        gravity: Vector3dc, wind: Vector3dc,
    ): Aabb {
        val scratch = WorldBuffers.current()
        val frame = scratch.buffer(2, 72).putDouble(seconds).putDouble(previous).putDouble(margin)
            .vector(gravity).vector(wind).rewind()
        val bounds = scratch.buffer(3, BLOCK_BYTES)
        sweep.invoke(layout, MemorySegment.ofBuffer(frame), state, MemorySegment.ofBuffer(bounds))
        return Aabb(bounds.double, bounds.double, bounds.double, bounds.double, bounds.double, bounds.double)
    }
}
