package io.github.micheanl.rendermesh.world.sync

import io.github.micheanl.rendermesh.ModelState
import io.github.micheanl.rendermesh.collision.Aabb
import io.github.micheanl.rendermesh.collision.rig.CollisionRig
import io.github.micheanl.rendermesh.world.ImpactListener
import io.github.micheanl.rendermesh.world.ModelCollider
import io.github.micheanl.rendermesh.world.WorldCollisions
import io.github.micheanl.rendermesh.world.modelCollisions
import io.github.micheanl.rendermesh.world.solids
import net.minecraft.world.level.CollisionGetter
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4x3d

internal sealed interface ModelShape {
    fun boxes(root: Matrix4x3d, state: ModelState?): List<Aabb>

    class Fixed(parts: List<Aabb>) : ModelShape {
        val local: List<Aabb> = java.util.List.copyOf(parts)
        init {
            require(local.size in 1..MAX_PARTS && local.all { it.width > 0 && it.height > 0 && it.depth > 0 })
        }
        override fun boxes(root: Matrix4x3d, state: ModelState?) = local.map { WorldCollisions.bounds(it, root) }
    }

    class Animated(private val rig: CollisionRig) : ModelShape {
        override fun boxes(root: Matrix4x3d, state: ModelState?): List<Aabb> {
            rig.place(root, state?.pose)
            return rig.solids()
        }
    }

    fun transform(placement: Placement, state: ModelState?, bounce: Double): Solidity {
        val root = placement.copy(position = Vec3.ZERO).matrix()
        return Solidity(boxes(root, state), bounce)
    }
}

internal class ModelSolids(private val level: CollisionGetter, private val impact: ImpactListener? = null) : AutoCloseable {
    var handle: ModelCollider? = null
        private set
    private var last: Solidity = Solidity.EMPTY
    private var pivot = Vec3.ZERO

    fun apply(shape: Solidity, position: Vec3) {
        if (shape.boxes.isEmpty()) {
            if (handle != null) close()
            return
        }
        if (shape == last && position == pivot) return
        val parts = shape.at(position)
        val current = handle?.also { it.update(parts) } ?: level.modelCollisions().add(parts).also {
            it.onImpact = impact
            handle = it
        }
        current.restitution = shape.restitution
        last = shape
        pivot = position
    }

    override fun close() {
        handle?.close()
        handle = null
        last = Solidity.EMPTY
    }
}
