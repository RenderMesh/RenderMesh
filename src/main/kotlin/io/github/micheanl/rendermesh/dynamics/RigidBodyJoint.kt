package io.github.micheanl.rendermesh.dynamics

import org.joml.Vector3fc

class RigidBodyJoint(
    val name: String,
    val type: Type,
    val first: Int,
    val second: Int,
    val position: Vector3fc,
    val rotation: Vector3fc,
    val minTravel: Vector3fc,
    val maxTravel: Vector3fc,
    val minAngle: Vector3fc,
    val maxAngle: Vector3fc,
    val linearSpring: Vector3fc,
    val angularSpring: Vector3fc,
) {
    enum class Type { SPRING, GENERIC, POINT, CONE, SLIDER, HINGE }
}
