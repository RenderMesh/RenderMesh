package io.github.micheanl.rendermesh.preview.viewport

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sqrt
import kotlin.math.tan
import kotlinx.serialization.Serializable
import org.joml.Quaterniond
import org.joml.Vector3d

@Serializable
internal data class SavedView(
    val x: Double, val y: Double, val z: Double,
    val yaw: Float, val pitch: Float, val roll: Float = 0f,
    val fov: Float = 70f, val distance: Double = 5.0, val height: Double = 0.0,
) {
    fun valid() = x.isFinite() && y.isFinite() && z.isFinite() && yaw.isFinite() && pitch in -90f..90f &&
        roll.isFinite() && fov in 1f..135f && distance in 0.06..1e8 && (height == 0.0 || height in 0.001..1e8)

    fun orientation(): Quaterniond = Quaterniond().rotationYXZ(
        PI - Math.toRadians(yaw.toDouble()), -Math.toRadians(pitch.toDouble()), Math.toRadians(roll.toDouble()),
    )

    private fun forward() = orientation().transform(Vector3d(0.0, 0.0, -1.0))

    fun pivot(): Vector3d = Vector3d(x, y, z).fma(distance, forward())

    fun aim(target: Vector3d, depth: Double): SavedView {
        if (!target.isFinite || depth.isNaN()) return this
        val d = depth.coerceIn(0.06, 1e8)
        val pos = Vector3d(target).fma(-d, forward())
        return copy(x = pos.x, y = pos.y, z = pos.z, distance = d)
    }

    private val slope get() = tan(Math.toRadians(fov.toDouble()) / 2.0)

    fun orthographic() = if (height > 0.0) this else copy(height = (2.0 * distance * slope).coerceIn(0.001, 1e8))

    fun perspective() = if (height == 0.0) this else aim(pivot(), height / (2.0 * slope)).copy(height = 0.0)

    fun fit(target: Vector3d, radius: Double, aspect: Double): SavedView {
        if (!target.isFinite || !radius.isFinite() || !aspect.isFinite() || aspect <= 0.0) return this
        val margin = radius.coerceAtLeast(0.05) * 1.2
        val scale = minOf(aspect, 1.0)
        val tangent = slope * scale
        val d = maxOf(margin + 0.05, margin * sqrt(1.0 + tangent * tangent) / tangent)
        return aim(target, d).copy(height = if (height == 0.0) 0.0 else (2.0 * margin / scale).coerceAtMost(1e8))
    }

    fun zoom(amount: Double): SavedView {
        if (!amount.isFinite() || amount == 0.0) return this
        val factor = exp(-amount * 0.12)
        if (height > 0.0) return copy(height = (height * factor).coerceIn(0.001, 1e8))
        val depth = (distance * factor).coerceIn(0.06, 1e8)
        return if (depth == distance) this else aim(pivot(), depth)
    }

    fun orbit(dx: Double, dy: Double): SavedView {
        if (!dx.isFinite() || !dy.isFinite()) return this
        val horizontal = if (dx == 0.0) yaw else ((yaw + dx * .15) % 360.0).toFloat()
        val vertical = (pitch + dy * .15).coerceIn(-90.0, 90.0).toFloat()
        if (horizontal == yaw && vertical == pitch) return this
        return copy(yaw = horizontal, pitch = vertical).aim(pivot(), distance)
    }

    fun pan(dx: Double, dy: Double, viewportHeight: Double): SavedView {
        if (!viewportHeight.isFinite() || viewportHeight <= 0.0 || !dx.isFinite() || !dy.isFinite()) return this
        if (dx == 0.0 && dy == 0.0) return this
        val span = if (height > 0.0) height else 2.0 * distance * slope
        val shift = orientation().transform(Vector3d(-dx, dy, 0.0))
        val eye = Vector3d(x, y, z).fma(span / viewportHeight, shift)
        return if (eye.isFinite) copy(x = eye.x, y = eye.y, z = eye.z) else this
    }
}
