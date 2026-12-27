package io.github.micheanl.rendermesh.preview.viewport

import io.github.micheanl.rendermesh.preview.scene.Tool
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import org.joml.Matrix3d
import org.joml.Matrix4fc
import org.joml.Vector3d

internal class GizmoPicker {
    private val inverse = Matrix3d()
    private lateinit var active: GizmoMesh
    private var visible = 0
    private val query = SurfaceQuery { triangle -> visible and (1 shl active.partAt(triangle)) != 0 }
    private val eye = Vector3d()
    private val direction = Vector3d()

    fun pick(shape: GizmoMesh, axes: Matrix4fc, x: Double, y: Double, tolerance: Double = 3.0, halo: Double = 0.0): Int {
        if (!x.isFinite() || !y.isFinite() || !tolerance.isFinite() || tolerance < 0.0 || !halo.isFinite()) return -1
        if (!axes.isFinite || abs(axes.determinant3x3()) < 1e-5f) return -1
        fun outside(value: Double, a: Float, b: Float, c: Float): Boolean {
            val d = abs(value) - maxOf(tolerance, halo)
            return d > 0.0 && d * d > 1.17 * (a * a + b * b + c * c)
        }
        if (outside(x, axes.m00(), axes.m10(), axes.m20()) || outside(y, axes.m01(), axes.m11(), axes.m21())) return -1
        if (tolerance > 0.0 && shape.tool != Tool.ROTATE && x * x + y * y <= 36.0) return 3
        active = shape
        visible = shape.visibleParts(axes)
        inverse.set(axes).invert()
        inverse.transform(direction.set(0.0, 0.0, -1.0))
        val hit = trace(x, y)
        if (hit >= 0 || tolerance <= 0.0) return hit
        for (ring in 1..2) {
            val distance = tolerance * ring / 2
            for (i in offsets.indices step 2) {
                val nearby = trace(x + distance * offsets[i], y + distance * offsets[i + 1])
                if (nearby >= 0) return nearby
            }
        }
        return if (halo > 0 && shape.tool != Tool.SCALE) nearest(axes, x, y, halo) else -1
    }

    private fun nearest(axes: Matrix4fc, x: Double, y: Double, radius: Double): Int {
        var best = radius * radius
        var selected = -1
        for (axis in 0..2) {
            if (visible and (1 shl axis) == 0) continue
            val distance = if (active.tool == Tool.ROTATE) ringDistance(axes, axis, x, y)
            else segmentDistance(x, y, axes[axis, 0].toDouble(), axes[axis, 1].toDouble(), -.5)
            if (distance < best) {
                best = distance
                selected = axis
            }
        }
        return selected
    }

    private fun ringDistance(axes: Matrix4fc, axis: Int, x: Double, y: Double): Double {
        val u = (axis + 1) % 3
        val v = (axis + 2) % 3
        var ax = axes[u, 0].toDouble()
        var ay = axes[u, 1].toDouble()
        var best = Double.POSITIVE_INFINITY
        for (i in cosines.indices) {
            val bx = axes[u, 0] * cosines[i] + axes[v, 0] * sines[i]
            val by = axes[u, 1] * cosines[i] + axes[v, 1] * sines[i]
            best = minOf(best, segmentDistance(x - ax, y - ay, bx - ax, by - ay, 0.0))
            ax = bx
            ay = by
        }
        return best
    }

    private fun segmentDistance(x: Double, y: Double, dx: Double, dy: Double, start: Double): Double {
        val t = ((x * dx + y * dy) / (dx * dx + dy * dy).coerceAtLeast(1e-12)).coerceIn(start, 1.0)
        val u = x - t * dx
        val v = y - t * dy
        return u * u + v * v
    }

    private fun trace(x: Double, y: Double): Int {
        inverse.transform(eye.set(x, y, 256.0))
        if (!active.surface.ray(eye, direction, 512.0, query).isFinite()) return -1
        return active.partAt(query.triangle)
    }

    private companion object {
        val cosines = DoubleArray(GizmoMesh.RING_SIDES) { cos(2.0 * PI * (it + 1) / GizmoMesh.RING_SIDES) }
        val sines = DoubleArray(GizmoMesh.RING_SIDES) { sin(2.0 * PI * (it + 1) / GizmoMesh.RING_SIDES) }
        val offsets = doubleArrayOf(-1.0, 0.0, 1.0, 0.0, 0.0, -1.0, 0.0, 1.0, -.707, -.707, .707, .707, -.707, .707, .707, -.707)
    }
}
