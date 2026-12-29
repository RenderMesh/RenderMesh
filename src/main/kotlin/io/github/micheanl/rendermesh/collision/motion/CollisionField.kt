package io.github.micheanl.rendermesh.collision.motion

import io.github.micheanl.rendermesh.collision.Aabb
import io.github.micheanl.rendermesh.ffm.MotionKernel
import java.util.RandomAccess

class CollisionField(obstacles: List<Aabb>) : AbstractList<Aabb>(), RandomAccess {
    private val snapshot = java.util.List.copyOf(obstacles)
    internal val data = MotionKernel.prepare(snapshot)
    override val size get() = snapshot.size
    override fun get(index: Int) = snapshot[index]
}
