package io.github.micheanl.rendermesh.collision.motion

import kotlin.math.exp
import kotlin.math.expm1
import org.joml.Vector3d
import org.joml.Vector3dc

class ProjectileMotion(origin: Vector3dc, initialVelocity: Vector3dc, val gravity: Double, val drag: Double) {
    val position = Vector3d(origin)
    val velocity = Vector3d(initialVelocity)

    init {
        require(position.isFinite && velocity.isFinite && gravity.isFinite() && drag.isFinite() && drag >= 0.0)
    }

    fun displacement(seconds: Double, out: Vector3d): Vector3d {
        require(seconds >= 0.0 && seconds.isFinite())
        val factor = displacementFactor(seconds)
        return out.set(velocity).mul(factor).sub(0.0, drop(seconds, factor), 0.0)
    }

    fun advance(seconds: Double) {
        require(seconds >= 0.0 && seconds.isFinite())
        val factor = displacementFactor(seconds)
        position.fma(factor, velocity).sub(0.0, drop(seconds, factor), 0.0)
        velocity.mul(exp(-drag * seconds)).sub(0.0, gravity * factor, 0.0)
    }

    fun reflect(unitNormal: Vector3dc, restitution: Double) {
        require(restitution in 0.0..1.0)
        val approach = velocity.dot(unitNormal)
        if (approach < 0) velocity.fma(-(1.0 + restitution) * approach, unitNormal)
    }

    private fun drop(seconds: Double, factor: Double) = gravity * if (drag * seconds < 1e-6)
        seconds * seconds * (0.5 - drag * seconds / 6.0) else (seconds - factor) / drag

    private fun displacementFactor(seconds: Double) = if (drag == 0.0) seconds else -expm1(-drag * seconds) / drag
}
