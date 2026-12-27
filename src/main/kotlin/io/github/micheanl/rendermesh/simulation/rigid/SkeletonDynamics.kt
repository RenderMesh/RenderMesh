package io.github.micheanl.rendermesh.simulation.rigid

import io.github.micheanl.rendermesh.animation.Pose
import io.github.micheanl.rendermesh.animation.Skeleton
import io.github.micheanl.rendermesh.collision.Aabb
import io.github.micheanl.rendermesh.dynamics.BodyRef
import io.github.micheanl.rendermesh.dynamics.ModelDynamics
import io.github.micheanl.rendermesh.ffm.RigidWorld
import io.github.micheanl.rendermesh.simulation.GRAVITY
import io.github.micheanl.rendermesh.simulation.requireStep
import org.joml.Matrix4x3dc
import org.joml.Vector3d
import org.joml.Vector3dc

class SkeletonDynamics(
    dynamics: ModelDynamics, private val skeleton: Skeleton?, scale: Double,
) : AutoCloseable {
    private val bodies = dynamics.bodies
    internal val world = RigidWorld(dynamics, skeleton, scale)

    val isGpuAccelerated get() = world.isGpuAccelerated

    fun reset() = world.reset()

    fun position(index: Int, out: Vector3d): Vector3d = world.position(index, out)

    fun position(body: BodyRef, out: Vector3d): Vector3d = position(body.resolve(bodies), out)

    fun impulse(index: Int, point: Vector3dc, impulse: Vector3dc) = world.impulse(index, point, impulse)

    fun impulse(body: BodyRef, point: Vector3dc, impulse: Vector3dc) = impulse(body.resolve(bodies), point, impulse)

    fun update(
        pose: Pose?,
        root: Matrix4x3dc,
        seconds: Double,
        blocks: List<Aabb> = emptyList(),
        gravity: Vector3dc = GRAVITY,
    ) {
        require(pose?.skeleton === skeleton) { "Pose does not match the simulation skeleton" }
        requireStep(root, seconds, gravity)
        world.step(root, seconds, blocks, gravity, pose)
    }

    override fun close() = world.close()
}
