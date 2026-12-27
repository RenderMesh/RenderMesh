package io.github.micheanl.rendermesh.preview.viewport

import io.github.micheanl.rendermesh.camera.CameraView
import io.github.micheanl.rendermesh.preview.commands.*
import io.github.micheanl.rendermesh.preview.scene.Placement
import io.github.micheanl.rendermesh.preview.scene.Tool
import io.github.micheanl.rendermesh.preview.ui.*
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.round
import org.joml.Matrix4f
import org.joml.Matrix4x3d
import org.joml.Quaterniond
import org.joml.Vector3d
import org.joml.Vector4f

internal abstract class GizmoDrag(
    val tool: Tool, val axis: Int, val x: Double, val y: Double, val local: Boolean,
) {
    open val rotationDegrees: Double? get() = null
    abstract fun apply(item: Placement, mx: Double, my: Double, fine: Boolean = false, snap: Boolean = false, fast: Boolean = false)
}

internal class WorldAxisDrag(
    tool: Tool, axis: Int, private val initial: Double, x: Double, y: Double,
    private val scaleX: Double, private val scaleY: Double = scaleX,
) : GizmoDrag(tool, axis, x, y, false) {
    private var previous = 0.0
    private var offset = 0.0
    private var speed = 1.0
    override var rotationDegrees: Double? = initial.takeIf { tool == Tool.ROTATE }
        private set

    override fun apply(item: Placement, mx: Double, my: Double, fine: Boolean, snap: Boolean, fast: Boolean) {
        val dx = (mx - x) * scaleX
        val dy = (my - y) * scaleY
        val delta = when {
            tool == Tool.ROTATE -> dx - dy * .01
            axis == 0 -> (dx - dy) * .01
            axis == 1 -> -dy * .01
            else -> (dy - dx) * .01
        }
        if (!delta.isFinite()) return
        val rate = when {
            fine -> .1
            fast -> 10.0
            else -> 1.0
        }
        if (rate != speed) {
            offset += (speed - rate) * previous
            speed = rate
        }
        previous = delta
        val distance = offset + delta * speed
        val increment = if (tool == Tool.ROTATE) 15.0 else .25
        val value = initial + if (snap) round(distance / increment) * increment else distance
        if (tool == Tool.ROTATE) {
            rotationDegrees = value
            item.set(6 + axis, value)
        } else item.set(axis, value)
    }
}

internal class TransformGizmo(private val local: () -> Boolean) : AutoCloseable {
    private val center = Vector3d()
    private val clip = Vector4f()
    private val axis = Vector3d()
    private val pose = Matrix4x3d()
    private val dx = DoubleArray(3)
    private val dy = DoubleArray(3)
    private val transform = Matrix4f()
    private val renderer = GizmoRenderer()
    private val picker = GizmoPicker()
    private val shapes = arrayOfNulls<GizmoMesh>(Tool.entries.size)
    private fun shape(tool: Tool) = shapes[tool.ordinal] ?: GizmoMesh(tool).also { shapes[tool.ordinal] = it }
    private var cx = 0.0
    private var cy = 0.0
    private var step = 0.0
    private var unitsPerPixel = 0.0
    private var hover = -1

    private class ProjectedDrag(
        tool: Tool, axis: Int, x: Double, y: Double, val values: DoubleArray,
        val ux: Double, val uy: Double, val vx: Double, val vy: Double, val step: Double,
        val unitsPerPixel: Double, val cx: Double, val cy: Double, local: Boolean,
        val right: Vector3d, val up: Vector3d,
    ) : GizmoDrag(tool, axis, x, y, local) {
        private fun angle(x: Double, y: Double): Double {
            val u = x - cx
            val v = y - cy
            return atan2(ux * v - uy * u, u * vy - v * vx)
        }

        private val horizontal = DragDistance(x)
        private val vertical = DragDistance(y)
        private val turn = DragDistance(angle(x, y))
        private val base = Quaterniond().rotationYXZ(Math.toRadians(values[7]), Math.toRadians(values[6]), Math.toRadians(values[8]))
        private val rotation = Quaterniond()
        private val change = Vector3d()

        override fun apply(item: Placement, mx: Double, my: Double, fine: Boolean, snap: Boolean, fast: Boolean) {
            val deltaX = horizontal.update(mx, fine)
            val deltaY = vertical.update(my, fine)
            fun quantize(value: Double, increment: Double) = if (snap) round(value / increment) * increment else value
            if (axis >= 4) {
                val determinant = ux * vy - uy * vx
                if (abs(determinant) < 1.0) return
                val du = (deltaX * vy - deltaY * vx) / determinant
                val dv = (deltaY * ux - deltaX * uy) / determinant
                val a = (axis - 3) % 3
                val b = (a + 1) % 3
                if (tool == Tool.SCALE) {
                    item.set(a + 3, quantize(values[a + 3] * (1.0 + du), .1))
                    item.set(b + 3, quantize(values[b + 3] * (1.0 + dv), .1))
                } else {
                    change.zero().setComponent(a, quantize(du * step, .25)).setComponent(b, quantize(dv * step, .25))
                    if (local) base.transform(change)
                    for (i in 0..2) item.set(i, values[i] + change.get(i))
                }
                return
            }
            when (tool) {
                Tool.MOVE -> {
                    val amount = (deltaX * ux + deltaY * uy) * step / (ux * ux + uy * uy).coerceAtLeast(1.0)
                    if (axis == 3) {
                        change.set(right).mul(deltaX).fma(-deltaY, up).mul(unitsPerPixel)
                        for (i in 0..2) item.set(i, values[i] + quantize(change.get(i), .25))
                    } else {
                        change.zero().setComponent(axis, quantize(amount, .25))
                        if (local) base.transform(change)
                        for (i in 0..2) item.set(i, values[i] + change.get(i))
                    }
                }
                Tool.ROTATE -> {
                    val rotated = if (abs(ux * vy - uy * vx) < 110.0) (deltaX - deltaY) * 0.5
                    else Math.toDegrees(turn.update(angle(mx, my), fine, angular = true))
                    val angle = Math.toRadians(quantize(rotated, 15.0))
                    change.zero().setComponent(axis, 1.0)
                    rotation.rotationAxis(angle, change.x, change.y, change.z)
                    if (local) rotation.premul(base) else rotation.mul(base)
                    rotation.normalize().getEulerAnglesYXZ(change)
                    if (change.isFinite) for (i in 0..2) item.set(i + 6, Math.toDegrees(change.get(i)))
                }
                Tool.SCALE -> {
                    val amount = if (axis == 3) (deltaX - deltaY) / 128.0
                    else (deltaX * ux + deltaY * uy) / (ux * ux + uy * uy).coerceAtLeast(1.0)
                    for (i in 0..2) if (i == axis || axis == 3) {
                        item.set(i + 3, quantize(values[i + 3] * (1.0 + amount), 0.1))
                    }
                }
            }
        }
    }

    override fun close() {
        renderer.close()
        shapes.forEach { it?.close() }
        shapes.fill(null)
    }

    fun press(view: CameraView, canvas: EditorCanvas, item: Placement, tool: Tool): GizmoDrag? {
        if (!layout(view, canvas, item, tool) || hover < 0) return null
        val localAxes = local()
        if (!localAxes && hover in 0..2 && tool != Tool.SCALE) {
            val initial = item.values[if (tool == Tool.ROTATE) 6 + hover else hover]
            return WorldAxisDrag(tool, hover, initial, canvas.mx, canvas.my, canvas.view.pointerScaleX, canvas.view.pointerScaleY)
        }
        val u = when {
            hover >= 4 -> (hover - 3) % 3
            tool == Tool.ROTATE -> (hover + 1) % 3
            else -> hover % 3
        }
        val v = (u + 1) % 3
        return ProjectedDrag(tool, hover, canvas.mx, canvas.my, item.values.clone(), dx[u], dy[u], dx[v], dy[v],
            step, unitsPerPixel, cx, cy, localAxes,
            Vector3d(view.viewRotation.m00().toDouble(), view.viewRotation.m10().toDouble(), view.viewRotation.m20().toDouble()),
            Vector3d(view.viewRotation.m01().toDouble(), view.viewRotation.m11().toDouble(), view.viewRotation.m21().toDouble()))
    }

    private fun layout(view: CameraView, canvas: EditorCanvas, item: Placement, tool: Tool, pick: Boolean = true): Boolean {
        item.position(center).sub(view.position)
        val matrix = view.projectionView
        matrix.transform(clip.set(center.x.toFloat(), center.y.toFloat(), center.z.toFloat(), 1f))
        if (clip.w <= 1e-5f || !clip.isFinite) return false
        val halfW = canvas.width * 0.5
        val halfH = canvas.height * 0.5
        cx = (1.0 + clip.x / clip.w) * halfW
        cy = (1.0 - clip.y / clip.w) * halfH
        if (cx !in -300.0..canvas.width + 300.0 || cy !in -300.0..canvas.height + 300.0) return false
        val unit = minOf(canvas.width / 1858.0, canvas.height / 1057.0)
        val size = unit * if (tool == Tool.ROTATE) GizmoMesh.ROTATION_RADIUS else GizmoMesh.LINEAR_RADIUS
        val w = clip.w.toDouble()
        unitsPerPixel = w / (halfH * abs(view.projection.m11())).coerceAtLeast(0.0001)
        step = size * unitsPerPixel
        item.pose(pose)
        hover = -1
        val rotation = view.viewRotation
        val oriented = tool == Tool.SCALE || local()
        for (i in 0..2) {
            axis.zero().setComponent(i, 1.0)
            if (oriented) pose.transformDirection(axis).normalize()
            matrix.transform(clip.set(axis.x.toFloat(), axis.y.toFloat(), axis.z.toFloat(), 0f))
            dx[i] = (clip.x * halfW - (cx - halfW) * clip.w) * step / w
            dy[i] = (-clip.y * halfH - (cy - halfH) * clip.w) * step / w
            val depth = size * (rotation.m02() * axis.x + rotation.m12() * axis.y + rotation.m22() * axis.z)
            transform.setColumn(i, clip.set(dx[i].toFloat(), -dy[i].toFloat(), depth.toFloat(), 0f))
        }
        if (!transform.isFinite || abs(transform.determinant3x3()) < 1e-5f) return false
        if (pick) {
            val halo = if (oriented) 0.0 else 12.0 * unit
            hover = picker.pick(shape(tool), transform, canvas.mx - cx, cy - canvas.my, halo = halo)
        }
        return true
    }

    fun draw(
        view: CameraView, canvas: EditorCanvas, item: Placement, tool: Tool,
        axis: Int? = null, hoverEnabled: Boolean = true,
    ) {
        if (!layout(view, canvas, item, tool, pick = hoverEnabled && axis == null)) return
        val selected = axis ?: hover
        renderer.draw(canvas, shape(tool), transform, cx, cy, selected)
    }
}
