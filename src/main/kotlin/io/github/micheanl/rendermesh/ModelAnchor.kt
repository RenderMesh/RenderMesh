package io.github.micheanl.rendermesh

import io.github.micheanl.rendermesh.animation.Pose
import io.github.micheanl.rendermesh.camera.CameraLens
import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.joml.Vector3f
import org.joml.Vector3fc

open class ModelAnchor @JvmOverloads constructor(val name: String, rest: Matrix4fc, val joint: Int = -1) {
    val rest: Matrix4fc = Matrix4f(rest)

    init {
        require(joint >= -1 && rest.isAffine && rest.isFinite)
    }

    fun transform(pose: Pose?, out: Matrix4f): Matrix4f =
        if (pose == null || joint < 0) out.set(rest) else pose.transform(joint, rest, out)
}

class ModelCamera @JvmOverloads constructor(
    name: String, val lens: CameraLens, rest: Matrix4fc, joint: Int = -1,
) : ModelAnchor(name, rest, joint)

class ModelLight @JvmOverloads constructor(
    name: String, val type: Type, rest: Matrix4fc, joint: Int = -1,
    color: Vector3fc = Vector3f(1f), val intensity: Float = 1f, val range: Float = Float.POSITIVE_INFINITY,
    val innerCone: Float = 0f, val outerCone: Float = (Math.PI / 4).toFloat(),
    val attenuation: Attenuation? = null,
) : ModelAnchor(name, rest, joint) {
    enum class Type { DIRECTIONAL, POINT, SPOT, AMBIENT }

    data class Attenuation(
        val constant: Float = 1f, val linear: Float = 0f, val quadratic: Float = 0f, val exponent: Float? = null,
    ) {
        init {
            require(constant >= 0f && linear >= 0f && quadratic >= 0f)
            val sum = constant + linear + quadratic
            require(sum.isFinite() && sum > 0f)
            require(exponent == null || exponent.isFinite() && exponent >= 0f)
        }
    }

    val color: Vector3fc = Vector3f(color)

    init {
        require(color.isFinite && color.x() >= 0f && color.y() >= 0f && color.z() >= 0f)
        require(intensity.isFinite() && intensity >= 0f && range > 0f)
        require(innerCone >= 0f && outerCone > innerCone && outerCone <= (Math.PI / 2).toFloat())
        require(attenuation == null || type == Type.POINT || type == Type.SPOT)
        require(attenuation?.exponent == null || type == Type.SPOT && innerCone == 0f)
    }
}
