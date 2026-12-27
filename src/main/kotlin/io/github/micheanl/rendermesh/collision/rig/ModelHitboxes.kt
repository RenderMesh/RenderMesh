package io.github.micheanl.rendermesh.collision.rig

import io.github.micheanl.rendermesh.Model
import io.github.micheanl.rendermesh.collision.Aabb
import io.github.micheanl.rendermesh.collision.Shape
import org.joml.Vector3f

class ModelHitboxes private constructor(val bounds: Aabb, val boxes: List<Hitbox>) {
    private class Extent {
        private val min = Vector3f(Float.POSITIVE_INFINITY)
        private val max = Vector3f(Float.NEGATIVE_INFINITY)

        fun include(vertex: Vector3f) {
            min.min(vertex)
            max.max(vertex)
        }

        fun bounds() = Aabb(min.x.toDouble(), min.y.toDouble(), min.z.toDouble(),
            max.x.toDouble(), max.y.toDouble(), max.z.toDouble())
    }

    companion object {
        private const val MIN_HALF_SIZE = 1e-4

        fun measure(model: Model): ModelHitboxes {
            val mesh = model.mesh
            val joints = model.skeleton?.joints.orEmpty()
            val extents = arrayOfNulls<Extent>(joints.size + 1)
            val full = Extent()
            val vertex = Vector3f()
            for (i in 0 until mesh.vertexCount) {
                mesh.position(i, vertex)
                full.include(vertex)
                val joint = mesh.dominantJoint(i)
                if (joint >= 0) joints[joint].inverseBind.transformPosition(vertex)
                val extent = extents[joint + 1] ?: Extent().also { extents[joint + 1] = it }
                extent.include(vertex)
            }
            val boxes = extents.mapIndexedNotNull { i, extent ->
                if (extent == null) return@mapIndexedNotNull null
                val box = extent.bounds()
                val shape = Shape.Cuboid(maxOf(box.width / 2, MIN_HALF_SIZE), maxOf(box.height / 2, MIN_HALF_SIZE),
                    maxOf(box.depth / 2, MIN_HALF_SIZE))
                val name = if (i == 0) "body" else joints[i - 1].name.ifBlank { "joint-${i - 1}" }
                Hitbox(name, shape, box.center(), i - 1)
            }
            return ModelHitboxes(full.bounds(), boxes)
        }
    }
}
