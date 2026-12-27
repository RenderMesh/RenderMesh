package io.github.micheanl.rendermesh.dynamics

import org.joml.Vector3fc

class RigidBody(
    val name: String,
    val bone: Int,
    val group: Int,
    val excluded: Int,
    val shape: Shape,
    val size: Vector3fc,
    val position: Vector3fc,
    val rotation: Vector3fc,
    val mass: Float,
    val damping: Float,
    val angularDamping: Float,
    val rebound: Float,
    val friction: Float,
    val mode: Mode,
) {
    enum class Shape { SPHERE, BOX, CAPSULE }
    enum class Mode { BONE, DYNAMIC, ROTATION }

    init {
        require(group in 0..15 && excluded in 0..65535)
        require(size.isFinite && position.isFinite && rotation.isFinite)
        require(mass.isFinite() && mass >= 0f && damping.isFinite() && angularDamping.isFinite())
        require(rebound.isFinite() && friction.isFinite())
    }
}
