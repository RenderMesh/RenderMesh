package io.github.micheanl.rendermesh.collision.motion

import io.github.micheanl.rendermesh.collision.Aabb
import io.github.micheanl.rendermesh.ffm.MotionKernel
import kotlin.math.abs
import org.joml.Vector3d
import org.joml.Vector3dc

class MotionSolver {
    private var kernel: MotionKernel? = null
    private val remaining = Vector3d()
    private val resolved = Vector3d()
    private var hitAxis = -1
    private var hitTime = 0.0
    val normal: Vector3dc
        field = Vector3d()
    val velocity: Vector3dc
        field = Vector3d()
    var grounded = false
        private set
    var firstImpact = Double.POSITIVE_INFINITY
        private set

    fun move(bounds: Aabb, travel: Vector3dc, obstacles: List<Aabb>, rebound: Double = 0.0): Vector3dc =
        if (obstacles is CollisionField && obstacles.size >= INDEX_MIN)
            nativeMove(bounds, null, travel, obstacles, rebound)
        else resolve(travel, rebound) { clip(bounds, obstacles) }

    fun move(parts: List<Aabb>, travel: Vector3dc, obstacles: List<Aabb>, rebound: Double = 0.0): Vector3dc =
        if (obstacles is CollisionField && obstacles.size >= INDEX_MIN ||
            parts.size >= BATCH_MIN && obstacles.size >= INDEX_MIN)
            nativeMove(null, parts, travel, obstacles, rebound)
        else resolve(travel, rebound) {
            for (i in parts.indices) clip(parts[i], obstacles)
        }

    private fun nativeMove(
        single: Aabb?, parts: List<Aabb>?, travel: Vector3dc, walls: List<Aabb>, rebound: Double,
    ): Vector3dc {
        val engine = kernel ?: MotionKernel().also { kernel = it }
        engine.solve(single, parts, travel, walls, rebound, resolved, velocity, normal)
        grounded = engine.grounded
        firstImpact = engine.firstImpact
        return resolved
    }

    private inline fun resolve(travel: Vector3dc, rebound: Double, findImpact: () -> Unit): Vector3dc {
        require(travel.isFinite && rebound in 0.0..1.0)
        remaining.set(travel)
        velocity.set(travel)
        resolved.zero()
        normal.zero()
        grounded = false
        firstImpact = Double.POSITIVE_INFINITY
        repeat(if (rebound == 0.0) 3 else 8) {
            if (remaining.lengthSquared() == 0.0) return resolved
            hitTime = 1.0
            hitAxis = -1
            findImpact()
            if (hitAxis == -1) return resolved.add(remaining)
            if (it == 0) firstImpact = hitTime
            val direction = if (remaining[hitAxis] > 0) -1.0 else 1.0
            if (hitAxis == 1 && direction > 0) grounded = true
            normal.setComponent(hitAxis, direction)
            resolved.fma(hitTime, remaining)
            remaining.mul(1.0 - hitTime)
            remaining.setComponent(hitAxis, -remaining[hitAxis] * rebound)
            velocity.setComponent(hitAxis, -velocity[hitAxis] * rebound)
        }
        return resolved
    }

    private fun clip(body: Aabb, obstacles: List<Aabb>) {
        for (i in obstacles.indices) clip(body, obstacles[i])
    }

    private fun clip(body: Aabb, wall: Aabb) {
        var enter = Double.NEGATIVE_INFINITY
        var exit = Double.POSITIVE_INFINITY
        var side = -1
        for (axis in 0..2) {
            val delta = remaining[axis]
            val offset = resolved[axis]
            val low = wall.min(axis) - (body.max(axis) + offset)
            val high = wall.max(axis) - (body.min(axis) + offset)
            if (abs(delta) <= EPSILON) {
                if (low >= -EPSILON || high <= EPSILON) return
                continue
            }
            val near = (if (delta > 0.0) low else high) / delta
            val far = (if (delta > 0.0) high else low) / delta
            if (near > enter) {
                enter = near
                side = axis
            }
            exit = minOf(far, exit)
            if (enter >= exit || exit <= 0.0 || enter > hitTime) return
        }
        if (side >= 0 && enter >= -EPSILON) {
            hitTime = maxOf(0.0, enter)
            hitAxis = side
        }
    }

    private companion object {
        const val INDEX_MIN = 64
        const val BATCH_MIN = 8
        const val EPSILON = 1e-9
    }
}
