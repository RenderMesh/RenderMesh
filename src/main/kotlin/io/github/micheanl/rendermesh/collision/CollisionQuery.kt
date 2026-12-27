package io.github.micheanl.rendermesh.collision

import org.joml.Vector3d
import org.joml.Vector3dc

class CollisionQuery {
    private val simplex = GjkSimplex()
    private val axis = Vector3d()
    private val point = Vector3d()
    private val corner = Vector3d()
    private val zero = Vector3d()
    private val nearest = Vector3d()
    val normal: Vector3dc
        field = Vector3d()

    fun ray(origin: Vector3dc, direction: Vector3dc, limit: Double, target: Collider): Double {
        validateRay(origin, direction, limit)
        return rayCandidate(origin, direction, limit, target).also { publishNormal(it.isFinite()) }
    }

    @PublishedApi
    @JvmSynthetic
    internal fun validateRay(origin: Vector3dc, direction: Vector3dc, limit: Double) {
        require(origin.isFinite && direction.isFinite && limit >= 0.0 && limit.isFinite())
    }

    @PublishedApi
    @JvmSynthetic
    internal fun publishNormal(hit: Boolean) {
        if (hit) normal.set(nearest) else normal.zero()
    }

    @PublishedApi
    @JvmSynthetic
    internal fun rayCandidate(origin: Vector3dc, direction: Vector3dc, limit: Double, target: Collider): Double {
        if (target.bounds.ray(origin, direction, limit) > limit) return Double.POSITIVE_INFINITY
        return cast(null, origin, direction, limit, target)
    }

    fun intersects(first: Collider, second: Collider): Boolean {
        normal.zero()
        return first.bounds.overlaps(second.bounds) && cast(first, zero, zero, 0.0, second) == 0.0
    }

    fun sweep(body: Collider, travel: Vector3dc, target: Collider): Double {
        require(travel.isFinite)
        val time = if (body.bounds.sweptOverlaps(target.bounds, travel)) cast(body, zero, travel, 1.0, target)
        else Double.POSITIVE_INFINITY
        publishNormal(time.isFinite())
        return time
    }

    private fun cast(body: Collider?, origin: Vector3dc, velocity: Vector3dc, limit: Double, target: Collider): Double {
        val start = body?.bounds
        val end = target.bounds
        if (start == null) axis.set(origin) else axis.set(start.minX + start.width * 0.5,
            start.minY + start.height * 0.5, start.minZ + start.depth * 0.5)
        axis.sub(end.minX + end.width * 0.5, end.minY + end.height * 0.5, end.minZ + end.depth * 0.5)
        if (axis.lengthSquared() == 0.0) axis.set(1.0, 0.0, 0.0)
        var nx = 0.0
        var ny = 0.0
        var nz = 0.0
        simplex.reset()
        var time = 0.0
        repeat(64) {
            axis.normalize()
            if (body == null) point.set(origin) else body.support(-axis.x, -axis.y, -axis.z, point)
            target.support(axis.x, axis.y, axis.z, corner)
            point.sub(corner).fma(time, velocity)
            val gap = axis.dot(point)
            if (gap > TOLERANCE) {
                val closing = -axis.dot(velocity)
                if (closing <= 0.0) return Double.POSITIVE_INFINITY
                val advance = gap / closing
                time += advance
                if (time > limit + TOLERANCE / closing) return Double.POSITIVE_INFINITY
                nx = axis.x
                ny = axis.y
                nz = axis.z
                point.fma(advance, velocity)
                simplex.advance(advance, velocity)
            }
            simplex.add(point)
            axis.set(simplex.closest)
            if (axis.lengthSquared() <= TOLERANCE * TOLERANCE) {
                nearest.set(nx, ny, nz)
                return minOf(time, limit)
            }
        }
        return Double.POSITIVE_INFINITY
    }

    private companion object {
        const val TOLERANCE = 1e-7
    }
}
