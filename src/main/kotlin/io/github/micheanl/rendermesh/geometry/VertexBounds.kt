package io.github.micheanl.rendermesh.geometry

import kotlin.math.sqrt
import org.joml.Vector3f

internal class VertexBounds {
    private val min = Vector3f(Float.POSITIVE_INFINITY)
    private val max = Vector3f(Float.NEGATIVE_INFINITY)

    fun include(x: Float, y: Float, z: Float) {
        min.x = minOf(min.x, x)
        min.y = minOf(min.y, y)
        min.z = minOf(min.z, z)
        max.x = maxOf(max.x, x)
        max.y = maxOf(max.y, y)
        max.z = maxOf(max.z, z)
    }

    fun sphere(): BoundingSphere {
        val x = ((min.x.toDouble() + max.x) * 0.5).toFloat()
        val y = ((min.y.toDouble() + max.y) * 0.5).toFloat()
        val z = ((min.z.toDouble() + max.z) * 0.5).toFloat()
        val dx = maxOf(max.x.toDouble() - x, x.toDouble() - min.x)
        val dy = maxOf(max.y.toDouble() - y, y.toDouble() - min.y)
        val dz = maxOf(max.z.toDouble() - z, z.toDouble() - min.z)
        val radius = sqrt(dx * dx + dy * dy + dz * dz).toFloat()
        require(radius.isFinite()) { "Model bounds exceed the supported range" }
        return BoundingSphere(x, y, z, radius)
    }
}
