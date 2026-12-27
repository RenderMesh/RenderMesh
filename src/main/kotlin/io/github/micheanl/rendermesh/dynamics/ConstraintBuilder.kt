package io.github.micheanl.rendermesh.dynamics

import io.github.micheanl.rendermesh.Angle
import io.github.micheanl.rendermesh.ModelDsl
import io.github.micheanl.rendermesh.dynamics.RigidBodyJoint.Type
import org.joml.Vector3f
import org.joml.Vector3fc

enum class Axis { X, Y, Z }

@ModelDsl
class ConstraintBuilder internal constructor(private val type: Type, pivot: Vector3fc) {
    private val origin = Vector3f(pivot)
    private val angles = Vector3f()
    private val linear = Limits()
    private val angular = Limits()

    init {
        if (type == Type.HINGE) angle(Axis.Z)
        if (type == Type.SLIDER) travel(Axis.X)
    }

    fun position(x: Float, y: Float, z: Float) {
        origin.set(x, y, z)
    }

    fun rotation(x: Float, y: Float, z: Float) {
        angles.set(x, y, z)
    }

    fun rotation(x: Angle, y: Angle, z: Angle) =
        rotation(x.radians.toFloat(), y.radians.toFloat(), z.radians.toFloat())

    fun travel(axis: Axis, range: ClosedFloatingPointRange<Float>? = null, spring: Float = 0f) {
        require(type == Type.SPRING || type == Type.GENERIC || type == Type.SLIDER && axis == Axis.X) {
            "$type does not allow translation along $axis"
        }
        linear.set(axis, range, spring)
    }

    fun angle(axis: Axis, range: ClosedRange<Angle>, spring: Float = 0f) {
        require(!range.isEmpty()) { "Invalid joint limit: $range" }
        angle(axis, range.start.radians.toFloat()..range.endInclusive.radians.toFloat(), spring)
    }

    fun angle(axis: Axis, range: ClosedFloatingPointRange<Float>? = null, spring: Float = 0f) {
        require(when (type) {
            Type.HINGE -> axis == Axis.Z
            Type.SLIDER -> axis == Axis.X
            Type.POINT -> false
            else -> true
        }) { "$type does not support angle limits around $axis" }
        angular.set(axis, range, spring)
    }

    private inner class Limits {
        val low = Vector3f()
        val high = Vector3f()
        val stiffness = Vector3f()

        fun set(axis: Axis, range: ClosedFloatingPointRange<Float>?, spring: Float) {
            require(spring.isFinite() && spring >= 0f && (spring == 0f || type == Type.SPRING))
            if (range != null) {
                require(range.start.isFinite() && range.endInclusive.isFinite() && !range.isEmpty()) {
                    "Invalid joint limit: $range"
                }
            }
            low.setComponent(axis.ordinal, range?.start ?: 1f)
            high.setComponent(axis.ordinal, range?.endInclusive ?: 0f)
            stiffness.setComponent(axis.ordinal, spring)
        }
    }

    internal fun build(name: String, first: Int, second: Int): RigidBodyJoint {
        require(origin.isFinite && angles.isFinite)
        return RigidBodyJoint(
            name, type, first, second, Vector3f(origin), Vector3f(angles),
            Vector3f(linear.low), Vector3f(linear.high), Vector3f(angular.low), Vector3f(angular.high),
            Vector3f(linear.stiffness), Vector3f(angular.stiffness),
        )
    }
}
