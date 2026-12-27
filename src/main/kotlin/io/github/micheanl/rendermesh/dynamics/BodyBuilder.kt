package io.github.micheanl.rendermesh.dynamics

import io.github.micheanl.rendermesh.Angle
import io.github.micheanl.rendermesh.ModelDsl
import org.joml.Matrix4fc
import org.joml.Vector3f

@ModelDsl
sealed class ColliderBuilder {
    var group = 0
    var mass = 1f
    var damping = 0f
    var friction = 0.5f
    protected var excluded = 0
        private set

    fun exclude(vararg groups: Int) {
        for (id in groups) {
            require(id in 0..15) { "Invalid collision group: $id" }
            excluded = excluded or (1 shl id)
        }
    }

    protected fun validate() {
        require(group in 0..15 && mass.isFinite() && mass >= 0f)
        require(damping in 0f..1f && friction.isFinite() && friction >= 0f)
    }
}

class BodyBuilder internal constructor(rest: Matrix4fc?) : ColliderBuilder() {
    var mode = if (rest == null) RigidBody.Mode.DYNAMIC else RigidBody.Mode.BONE
    var angularDamping = 0f
    var rebound = 0f
    private var shape: RigidBody.Shape? = null
    private val size = Vector3f()
    private val origin = rest?.getTranslation(Vector3f()) ?: Vector3f()
    private val angles = Vector3f()

    fun position(x: Float, y: Float, z: Float) {
        origin.set(x, y, z)
    }

    fun rotation(x: Float, y: Float, z: Float) {
        angles.set(x, y, z)
    }

    fun rotation(x: Angle, y: Angle, z: Angle) =
        rotation(x.radians.toFloat(), y.radians.toFloat(), z.radians.toFloat())

    fun sphere(radius: Float) {
        require(radius > 0f)
        define(RigidBody.Shape.SPHERE, radius, 0f, 0f)
    }

    fun capsule(radius: Float, height: Float) {
        require(radius > 0f && height >= 0f)
        define(RigidBody.Shape.CAPSULE, radius, height, 0f)
    }

    fun box(halfX: Float, halfY: Float, halfZ: Float) {
        require(halfX > 0f && halfY > 0f && halfZ > 0f)
        define(RigidBody.Shape.BOX, halfX, halfY, halfZ)
    }

    private fun define(kind: RigidBody.Shape, x: Float, y: Float, z: Float) {
        check(shape == null) { "A rigid body can have only one collision shape" }
        size.set(x, y, z)
        shape = kind
    }

    internal fun build(name: String, bone: Int): RigidBody {
        validate()
        require(angularDamping in 0f..1f && rebound in 0f..1f)
        val kind = requireNotNull(shape) { "Missing collision shape: $name" }
        return RigidBody(
            name, bone, group, excluded, kind, Vector3f(size), Vector3f(origin), Vector3f(angles),
            mass, damping, angularDamping, rebound, friction, mode,
        )
    }
}
