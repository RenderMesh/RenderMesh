package io.github.micheanl.rendermesh.collision

import org.joml.Vector3d
import org.joml.Vector3dc

data class Aabb(
    val minX: Double, val minY: Double, val minZ: Double,
    val maxX: Double, val maxY: Double, val maxZ: Double,
) {
    init {
        require((maxX - minX).isFinite() && (maxY - minY).isFinite() && (maxZ - minZ).isFinite())
        require(minX <= maxX && minY <= maxY && minZ <= maxZ)
    }

    val width get() = maxX - minX
    val height get() = maxY - minY
    val depth get() = maxZ - minZ

    fun center() = Vector3d(minX + width * 0.5, minY + height * 0.5, minZ + depth * 0.5)

    fun overlaps(other: Aabb) = maxX >= other.minX && minX <= other.maxX &&
        maxY >= other.minY && minY <= other.maxY && maxZ >= other.minZ && minZ <= other.maxZ

    internal fun sweptOverlaps(other: Aabb, travel: Vector3dc): Boolean {
        for (axis in 0..2) {
            val delta = travel[axis]
            if (max(axis) + maxOf(delta, 0.0) < other.min(axis) ||
                min(axis) + minOf(delta, 0.0) > other.max(axis)) return false
        }
        return true
    }

    fun union(other: Aabb) = Aabb(minOf(minX, other.minX), minOf(minY, other.minY), minOf(minZ, other.minZ),
        maxOf(maxX, other.maxX), maxOf(maxY, other.maxY), maxOf(maxZ, other.maxZ))

    fun moved(offset: Vector3dc) = moved(offset.x(), offset.y(), offset.z())

    fun moved(x: Double, y: Double, z: Double) = Aabb(minX + x, minY + y, minZ + z, maxX + x, maxY + y, maxZ + z)

    fun inflate(margin: Double) = Aabb(minX - margin, minY - margin, minZ - margin, maxX + margin, maxY + margin, maxZ + margin)

    fun ray(origin: Vector3dc, direction: Vector3dc, limit: Double): Double {
        var near = 0.0
        var far = limit
        for (axis in 0..2) {
            val delta = direction[axis]
            val start = origin[axis]
            val min = min(axis)
            val max = max(axis)
            if (delta == 0.0) {
                if (start !in min..max) return Double.POSITIVE_INFINITY
            } else {
                val a = (min - start) / delta
                val b = (max - start) / delta
                near = maxOf(near, minOf(a, b))
                far = minOf(far, maxOf(a, b))
                if (near > far) return Double.POSITIVE_INFINITY
            }
        }
        return near
    }

    internal fun min(axis: Int) = when (axis) {
        0 -> minX
        1 -> minY
        else -> minZ
    }

    internal fun max(axis: Int) = when (axis) {
        0 -> maxX
        1 -> maxY
        else -> maxZ
    }
}
