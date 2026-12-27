package io.github.micheanl.rendermesh.preview.viewport

import io.github.micheanl.rendermesh.ModelBuilder
import io.github.micheanl.rendermesh.RenderDSL
import io.github.micheanl.rendermesh.preview.scene.Tool
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import org.joml.Matrix4fc
import org.joml.Matrix4x3d
import org.joml.Vector3f

internal class GizmoMesh(val tool: Tool) : AutoCloseable {
    val model = RenderDSL.model {
        for (i in 0..2) part("XYZ"[i].toString()) {
            val pen = Pen(this, i)
            if (tool == Tool.ROTATE) pen.ring() else pen.axis(tool == Tool.SCALE)
        }
        if (tool != Tool.ROTATE) {
            part("Pivot") { Pen(this, 0).box(0f, 0f, PIVOT, PIVOT) }
            for (i in 0..2) part(planes[i]) { Pen(this, i).box(0f, .277f, .005f, .045f) }
        }
    }

    val surface by lazy(LazyThreadSafetyMode.NONE) { SurfaceInstance(0, SurfaceTree(model), Matrix4x3d()) }
    fun visibleParts(transform: Matrix4fc): Int {
        if (tool == Tool.ROTATE) return 0b111
        var mask = 1 shl 3
        for (i in 0..2) {
            val x = transform[i, 0]
            val y = transform[i, 1]
            if (x * x + y * y >= 14f * 14f) mask = mask or (1 shl i)
            val a = (i + 1) % 3
            val b = (i + 2) % 3
            val area = abs(transform[a, 0] * transform[b, 1] - transform[a, 1] * transform[b, 0])
            if (area >= 600f) mask = mask or (1 shl (4 + i))
        }
        return mask
    }

    fun drawParts(transform: Matrix4fc, selected: Int): Int {
        val auxiliary = if (selected in 3..6) 1 shl selected else 0
        return visibleParts(transform) and (0b111 or auxiliary)
    }

    fun partAt(triangle: Int): Int {
        if (triangle !in 0 until model.mesh.triangleCount) return -1
        val index = triangle * 3
        return model.parts.indexOfFirst { index < it.firstIndex + it.indexCount }
    }

    override fun close() = model.close()

    private class Pen(val builder: ModelBuilder, val index: Int) {
        fun axis(scale: Boolean) {
            val end = if (scale) 1f - 2f * HANDLE else .82f
            box((end + PIVOT) * .5f, 0f, (end - PIVOT) * .5f, .017f)
            if (scale) return box(1f - HANDLE, 0f, HANDLE, HANDLE)
            val tip = Vector3f(1f, 0f, 0f)
            val center = Vector3f(end, 0f, 0f)
            val base = Array(8) { circle(it, 8, end, HANDLE) }
            for (i in base.indices) {
                val next = base[(i + 1) % base.size]
                face(base[i], next, tip)
                face(next, base[i], center)
            }
        }

        fun box(x: Float, offset: Float, length: Float, size: Float) {
            val corners = Array(8) { i ->
                Vector3f(x + if (i and 1 == 0) -length else length,
                    offset + if (i and 2 == 0) -size else size, offset + if (i and 4 == 0) -size else size)
            }
            for (i in 0..2) {
                val u = 1 shl ((i + 1) % 3)
                val v = 1 shl ((i + 2) % 3)
                val w = 1 shl i
                face(corners[0], corners[v], corners[u + v], corners[u])
                face(corners[w], corners[w + u], corners[7], corners[w + v])
            }
        }

        private fun circle(i: Int, count: Int, x: Float, radius: Float): Vector3f {
            val angle = 2.0 * PI * i / count
            return Vector3f(x, radius * cos(angle).toFloat(), radius * sin(angle).toFloat())
        }

        fun ring() {
            val slices = Array(RING_SIDES) { i ->
                arrayOf(circle(i, RING_SIDES, 0f, 1.024f), circle(i, RING_SIDES, .023f, .976f),
                    circle(i, RING_SIDES, -.023f, .976f))
            }
            for ((i, a) in slices.withIndex()) {
                val b = slices[(i + 1) % slices.size]
                for (j in 0..2) {
                    val k = (j + 1) % 3
                    face(a[j], b[j], b[k], a[k])
                }
            }
        }

        private fun face(a: Vector3f, b: Vector3f, c: Vector3f, d: Vector3f? = null) {
            val normal = Vector3f(b).sub(a).cross(Vector3f(c).sub(a)).normalize()
            val x = (3 - index) % 3
            val y = (x + 1) % 3
            val z = (x + 2) % 3
            fun vertex(v: Vector3f) = builder.vertex(v[x], v[y], v[z], nx = normal[x], ny = normal[y], nz = normal[z])
            val first = vertex(a)
            val second = vertex(b)
            val third = vertex(c)
            builder.triangle(first, second, third)
            if (d != null) builder.triangle(first, third, vertex(d))
        }
    }

    companion object {
        const val LINEAR_RADIUS = 116.0
        const val ROTATION_RADIUS = 78.0
        const val RING_SIDES = 48
        private const val PIVOT = .034f
        private const val HANDLE = .052f
        val axes = intArrayOf(0xe02410, 0x58ff24, 0x2f3deb)
        private val planes = listOf("YZ", "ZX", "XY")

        fun tint(part: Int, selected: Int): Int = when {
            part == selected -> -1
            part == 3 -> 0xffbfc2c6.toInt()
            else -> axes[if (part < 3) part else part - 4] or -0x1000000
        }
    }
}
