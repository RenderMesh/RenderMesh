package io.github.micheanl.rendermesh.world

import io.github.micheanl.rendermesh.collision.Aabb
import io.github.micheanl.rendermesh.ffm.BodyKernel
import kotlin.math.abs
import kotlin.math.ceil
import net.minecraft.world.phys.Vec3
import org.joml.Vector3d
import org.joml.Vector3dc

class PhysicsBody @JvmOverloads constructor(
    private val world: WorldCollisions,
    local: Aabb,
    val mass: Double = 1.0,
    val handle: ModelCollider? = null,
) {
    var local: Aabb = local
        private set
    val position = Vector3d()
    val velocity = Vector3d()
    val bounds get() = local.moved(position)
    var gravity = 9.81
    var drag = 0.0
    var rebound = 0.0
    var friction = 0.5
    var grounded = false
        private set

    init {
        require(mass.isFinite() && mass > 0.0) { "Mass must be finite and positive" }
    }

    fun impulse(momentum: Vector3dc) {
        addVelocity(Vector3d(momentum).div(mass))
    }

    @JvmOverloads
    fun impact(impact: ModelImpact, projectileMass: Double = 1.0): Boolean =
        impact.projectile && impact(impact.incoming, impact.normal, projectileMass)

    @JvmOverloads
    fun impact(incoming: Vec3, normal: Vec3, projectileMass: Double = 1.0): Boolean {
        require(projectileMass.isFinite() && projectileMass > 0) { "Invalid projectile mass" }
        val relative = incoming.scale(20.0).subtract(velocity.x, velocity.y, velocity.z)
        val outgoing = ImpactEffects.reflectedVelocity(relative, normal, rebound)
        if (outgoing == relative) return false
        val delta = relative.subtract(outgoing).scale(1.0 / (1.0 + mass / projectileMass))
        addVelocity(Vector3d(delta.x, delta.y, delta.z))
        return true
    }

    private fun addVelocity(delta: Vector3d) {
        require(delta.add(velocity).isFinite) { "Invalid resulting velocity" }
        velocity.set(delta)
        if (velocity.y > 0.0) grounded = false
    }

    private val kernel = BodyKernel(local)

    internal fun reshape(parts: List<Aabb>) {
        require(parts.isNotEmpty())
        val bounds = parts.reduce(Aabb::union)
        kernel.reshape(parts)
        local = bounds
        grounded = false
    }

    internal fun restore(speed: Vec3, supported: Boolean) {
        require(speed.isFinite)
        velocity.set(speed.x, speed.y, speed.z)
        grounded = supported
    }

    internal fun moveTo(point: Vec3) {
        position.set(point.x, point.y, point.z)
        grounded = false
    }

    internal fun sweep(seconds: Double, origin: Vector3dc = position, speed: Vector3dc = velocity): Aabb {
        val start = local.moved(origin)
        val dx = speed.x() * seconds
        val dz = speed.z() * seconds
        val dy = abs(speed.y()) * seconds + abs(gravity) * seconds * seconds + SUPPORT_MARGIN
        val low = if (rebound == 0.0) 0.0 else -1.0
        return Aabb(
            start.minX + minOf(dx, low * dx), start.minY - dy, start.minZ + minOf(dz, low * dz),
            start.maxX + maxOf(dx, low * dx), start.maxY + dy, start.maxZ + maxOf(dz, low * dz),
        )
    }

    fun step(seconds: Double): Vector3dc {
        require(seconds in 0.0..60.0) { "Split elapsed time into steps of at most 60 seconds" }
        require(position.isFinite && velocity.isFinite && gravity.isFinite() && drag.isFinite() && drag >= 0.0)
        require(rebound in 0.0..1.0 && friction.isFinite() && friction >= 0.0) { "Invalid surface response" }
        if (seconds == 0.0) return Vector3d()
        val next = Vector3d(position)
        val speed = Vector3d(velocity)
        var steps = ceil(seconds * SUBSTEPS_PER_SECOND).toInt()
        val dt = seconds / steps
        val previous = world.ignored
        try {
            if (handle != null) world.ignored = handle
            while (steps > 0) {
                val batch = minOf(steps, QUERY_STEPS)
                val area = sweep(dt * batch, next, speed)
                if (!world.isLoaded(area)) return Vector3d()
                kernel.advance(next, speed, world.boxes(area.inflate(SUPPORT_MARGIN)), dt, gravity, drag, rebound, friction, batch)
                steps -= batch
            }
        } finally {
            world.ignored = previous
        }
        handle?.update(local.moved(next))
        val displacement = next.sub(position, Vector3d())
        position.set(next)
        velocity.set(speed)
        grounded = kernel.grounded
        return displacement
    }

    private companion object {
        const val SUBSTEPS_PER_SECOND = 60
        const val QUERY_STEPS = 15
        const val SUPPORT_MARGIN = 2e-6
    }
}
