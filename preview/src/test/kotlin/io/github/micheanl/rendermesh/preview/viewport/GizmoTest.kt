package io.github.micheanl.rendermesh.preview.viewport

import io.github.micheanl.rendermesh.preview.commands.*
import io.github.micheanl.rendermesh.preview.scene.Placement
import io.github.micheanl.rendermesh.preview.scene.Tool
import io.github.micheanl.rendermesh.preview.ui.Viewport
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random
import org.joml.Matrix3x2f
import org.joml.Matrix4f
import org.joml.Vector2f
import org.joml.Vector3f

internal fun gizmoChecks() {
    val picker = GizmoPicker()
    val front = Matrix4f().scaling(90f)
    for (i in 0..2) {
        val tint = GizmoMesh.tint(i, -1)
        val channels = listOf(tint shr 16 and 255, tint shr 8 and 255, tint and 255)
        check(tint ushr 24 == 255 && channels[i] >= 220)
        check(channels.indices.all { it == i || channels[it] < 100 })
    }
    for (tool in Tool.entries) {
        val shape = GizmoMesh(tool)
        shape.use {
            val mesh = shape.model.mesh
            val rotate = tool == Tool.ROTATE
            check(!mesh.hasVertexColors && mesh.hasNormals && mesh.trianglesOnly)
            check(mesh.triangleCount in 1..if (rotate) 900 else 150)
            check(shape.model.parts.size == if (rotate) 3 else 7)
            check(shape.partAt(-1) == -1 && shape.partAt(mesh.triangleCount) == -1)
            for ((i, part) in shape.model.parts.withIndex()) {
                check(GizmoMesh.tint(i, i) == -1)
                check(GizmoMesh.tint(i, -1) != -1)
                check(GizmoMesh.tint(i, (i + 1) % 3) == GizmoMesh.tint(i, -1))
                check(shape.partAt(part.firstIndex / 3) == i)
                check(shape.partAt((part.firstIndex + part.indexCount - 1) / 3) == i)
            }
            check(picker.pick(shape, front, 300.0, 0.0) == -1)
            check(picker.pick(shape, front, 0.0, 0.0, Double.NaN) == -1)
            check(picker.pick(shape, front, 0.0, 0.0, -1.0) == -1)
            check(picker.pick(shape, front, Double.NaN, 0.0) == -1)
            check(picker.pick(shape, Matrix4f().zero(), 0.0, 0.0) == -1)
            if (!rotate) {
                check(shape.drawParts(front, -1) == 0b11)
                check(shape.drawParts(front, 0) == 0b11)
                check(shape.drawParts(front, 3) == 0b1011)
                check(shape.drawParts(front, 6) == 0b1000011)
                check(picker.pick(shape, front, 0.0, 0.0) == 3)
                check(picker.pick(shape, front, 53.0, 0.0) == 0)
                check(picker.pick(shape, front, 0.0, 53.0) == 1)
                check(picker.pick(shape, front, 25.0, 25.0) == 6)
                check(picker.pick(shape, front, 25.0, 0.0) == 0)
                check(picker.pick(shape, front, 0.0, 25.0) == 1)
                check(picker.pick(shape, front, 5.0, 5.0) == 3)
                check(picker.pick(shape, front, 42.0, 3.0, 0.0) == -1)
                check(picker.pick(shape, front, 42.0, 3.0) == 0)
                check(picker.pick(shape, front, 4.5, 3.0, 0.0) == -1)
                val reference = Matrix4f().scaling(116f)
                check(picker.pick(shape, reference, 52.0, 1.8, 0.0) == 0)
                check(picker.pick(shape, reference, 52.0, 2.4, 0.0) == -1)
                check(picker.pick(shape, front, 25.0, 30.0, 0.0) == -1)
                for (i in -30..30) check(picker.pick(shape, front, 42.0, i / 10.0) == 0)
                check(picker.pick(shape, front, 86.0, 0.0, 0.0) == 0)
                check(picker.pick(shape, front, 86.0, 5.0, 0.0) == -1)
            } else {
                check(shape.drawParts(front, -1) == 0b111)
                check(picker.pick(shape, front, 63.5, 63.5, 0.0) == 2)
                val reference = Matrix4f().scaling(78f)
                check(picker.pick(shape, reference, 56.3, 56.3, 0.0) == 2)
                check(picker.pick(shape, reference, 57.0, 57.0, 0.0) == -1)
            }
            comparePicking(shape, picker)
        }
        check(shape.model.isClosed)
    }
    pointerChecks(picker)
    projectionChecks()
    worldAxisChecks()
}

private fun comparePicking(shape: GizmoMesh, picker: GizmoPicker) {
    val random = Random(452)
    val mesh = shape.model.mesh
    val visible = mutableSetOf<Int>()
    repeat(24) {
        fun angle() = random.nextDouble(-3.14, 3.14).toFloat()
        val axes = Matrix4f().scaling(90f).m20(15f).m21(-10f).rotateXYZ(angle(), angle(), angle())
        val mask = shape.visibleParts(axes)
        val points = Array(mesh.vertexCount) { i -> axes.transformPosition(mesh.position(i, Vector3f())) }
        for (i in 0 until mesh.triangleCount step 5) {
            val sample = Vector3f()
            for (j in 0..2) sample.add(points[mesh.indexAt(i * 3 + j)])
            sample.div(3f)
            val x = sample.x.toDouble()
            val y = sample.y.toDouble()
            var depth = Double.NEGATIVE_INFINITY
            var expected = -1
            for (k in 0 until mesh.indexCount step 3) {
                val a = points[mesh.indexAt(k)]
                val b = points[mesh.indexAt(k + 1)]
                val c = points[mesh.indexAt(k + 2)]
                val det = (b.y - c.y) * (a.x - c.x) + (c.x - b.x) * (a.y - c.y)
                if (abs(det) < .00001f) continue
                val u = ((b.y - c.y) * (x - c.x) + (c.x - b.x) * (y - c.y)) / det
                val v = ((c.y - a.y) * (x - c.x) + (a.x - c.x) * (y - c.y)) / det
                val w = 1.0 - u - v
                if (u < 0 || v < 0 || w < 0) continue
                val z = u * a.z + v * b.z + w * c.z
                if (z > depth && mask and (1 shl shape.partAt(k / 3)) != 0) {
                    depth = z
                    expected = shape.partAt(k / 3)
                }
            }
            val actual = picker.pick(shape, axes, x, y, 0.0)
            check(actual == expected) { "${shape.tool} at ($x, $y) expected $expected, picked $actual" }
            if (actual >= 0) {
                check(shape.drawParts(axes, actual) and (1 shl actual) != 0)
                visible.add(actual)
            }
        }
    }
    check(visible.containsAll(shape.model.parts.indices.toList())) { "${shape.tool} hit only $visible" }
}

private fun projectionChecks() {
    for (scale in listOf(.18f, .375f, .5f, .625f, 1f, 1.5f)) for (gui in 1..6) {
        val pose = Matrix3x2f().translation(.34f, -.562f).scale(scale)
        val axes = Matrix4f().rotationXYZ(.15f, -.5f, .7f).scale(90f)
        val projection = GizmoProjection(pose, gui, axes, 715.537, 409.718)
        check(projection.radius * gui in 1..960)
        for (i in 0..24) {
            val point = Vector3f(cos(i.toFloat()), sin(i.toFloat()), 0f)
            val local = axes.transformPosition(Vector3f(point))
            val expected = pose.transformPosition(Vector2f(715.537f + local.x, 409.718f - local.y))
            val pip = projection.model.transformPosition(point).mul(projection.scale)
            check(abs(pip.x) <= projection.radius && abs(pip.y) <= projection.radius)
            val actual = projection.pose.transformPosition(Vector2f(pip.x, -pip.y))
            check(actual.distance(expected) < .001f) { "$expected vs $actual ($scale, $gui)" }
        }
    }
}

private fun worldAxisChecks() {
    fun near(actual: Double?, expected: Double) = check(actual != null && abs(actual - expected) < 1e-8) {
        "Expected $expected, got $actual"
    }
    for (gui in 1..8) for (w in listOf(1280, 1858, 1920, 2560)) for (h in listOf(720, 1057, 1080)) {
        val width = Math.ceilDiv(w, gui)
        val height = Math.ceilDiv(h, gui)
        val view = Viewport(width, height, h, gui, physicalWidth = w)
        fun x(px: Int) = view.logical(px.toDouble() * width / w)
        fun y(px: Int) = view.logical(px.toDouble() * height / h)
        val yaw = WorldAxisDrag(Tool.ROTATE, 1, 0.0, x(892), y(644), view.pointerScaleX, view.pointerScaleY)
        yaw.apply(Placement(1), x(988), y(630))
        near(yaw.rotationDegrees, 96.14)
    }
    for (density in listOf(.75, 1.0, 1.25, 1.5, 2.0, 3.0)) {
        fun drag(tool: Tool, axis: Int, initial: Double, x: Double, y: Double) =
            WorldAxisDrag(tool, axis, initial, x / density, y / density, density)
        val item = Placement(1)
        val move = drag(Tool.MOVE, 2, 0.0, 762.0, 658.0)
        move.apply(item, 971 / density, 555 / density)
        near(item.z, -3.12)
        move.apply(item, 472 / density, 730 / density)
        near(item.z, 3.62)
        val x = drag(Tool.MOVE, 0, 4.97, 796.0, 453.0)
        x.apply(item, 1117 / density, 435 / density)
        near(item.x, 8.36)
        check(item.y == 0.0 && x.rotationDegrees == null)
        val fast = drag(Tool.MOVE, 2, -3.65, 752.0, 587.0)
        fast.apply(item, 991 / density, 582 / density, fast = true)
        near(item.z, -28.05)
        fast.apply(item, 963 / density, 583 / density, fast = true)
        near(item.z, -25.15)
        val yaw = drag(Tool.ROTATE, 1, 0.0, 892.0, 644.0)
        yaw.apply(item, 988 / density, 630 / density)
        near(item.values[7], 96.14)
        val turn = drag(Tool.ROTATE, 1, 96.14, 675.0, 693.0)
        turn.apply(item, 651 / density, 740 / density, fast = true)
        near(turn.rotationDegrees, -148.56)
        near(item.values[7], 211.44)
        turn.apply(item, 693 / density, 729 / density, fast = true)
        near(turn.rotationDegrees, 272.54)
        near(item.values[7], 272.54)
        check(item.values[6] == 0.0 && item.values[8] == 0.0)
    }
    val item = Placement(1)
    val drag = WorldAxisDrag(Tool.MOVE, 0, .36, 787.0, 421.0, 1.0)
    drag.apply(item, 790.0, 420.0)
    near(item.x, .40)
    drag.apply(item, 896.0, 421.0, fast = true)
    near(item.x, 10.90)
    drag.apply(item, 609.0, 471.0, fast = true)
    near(item.x, -22.80)
    drag.apply(item, 619.0, 471.0, fine = true)
    near(item.x, -22.79)
    drag.apply(item, 619.0, 471.0, snap = true)
    near(item.x, -22.89)
    drag.apply(item, 619.0, 471.0)
    near(item.x, -22.79)
    val vertical = WorldAxisDrag(Tool.MOVE, 1, 0.0, 10.0, 10.0, 1.0)
    vertical.apply(item, 200.0, -20.0)
    near(item.y, .30)
    vertical.apply(item, Double.NaN, Double.NaN)
    vertical.apply(item, 100.0, 30.0)
    near(item.y, -.20)
    val roundTrip = WorldAxisDrag(Tool.MOVE, 0, 0.0, 0.0, 0.0, 1.0)
    for (i in 1..100) roundTrip.apply(item, i.toDouble(), 0.0)
    roundTrip.apply(item, 0.0, 0.0)
    check(item.x == 0.0)
}

private fun pointerChecks(picker: GizmoPicker) {
    GizmoMesh(Tool.MOVE).use { shape ->
        val axes = Matrix4f().m00(-50f).m01(95f).m10(-72f).m11(42f).m20(-126f).m21(-80f).m22(110f)
        check(picker.pick(shape, axes, 41.0, 32.0) == -1)
        check(picker.pick(shape, axes, 41.0, 32.0, halo = 12.0) == 2)
        check(picker.pick(shape, axes, 41.0, 32.0, tolerance = 0.0, halo = 12.0) == -1)
        check(picker.pick(shape, axes, 126.0, 80.0, halo = 12.0) == -1)
        check(picker.pick(shape, axes, 0.0, 0.0, halo = 12.0) == 3)
        axes.m00(-58f).m01(73f).m10(-18f).m11(65f).m20(-98f).m21(-64f)
        check(picker.pick(shape, axes, -86.0, -66.0, halo = 12.0) == 2)
        check(picker.pick(shape, axes, -55.0, 70.0, halo = 12.0) == 0)
    }
    GizmoMesh(Tool.ROTATE).use { shape ->
        val face = Matrix4f().scaling(78f)
        check(picker.pick(shape, face, 62.0, 62.0) == -1)
        check(picker.pick(shape, face, 62.0, 62.0, halo = 12.0) == 2)
        check(picker.pick(shape, face, 72.0, 72.0, halo = 12.0) == -1)
    }
}
