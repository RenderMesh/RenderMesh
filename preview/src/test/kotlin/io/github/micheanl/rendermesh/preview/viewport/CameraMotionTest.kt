package io.github.micheanl.rendermesh.preview.viewport

import io.github.micheanl.rendermesh.camera.CameraView
import io.github.micheanl.rendermesh.preview.commands.*
import kotlin.math.abs
import kotlin.random.Random
import org.joml.Quaternionf
import org.joml.Vector3d
import org.joml.Vector3f

internal fun cameraMotionTest() {
    val view = SavedView(2.0, 3.0, -5.0, 0f, 0f, fov = 90f)
    val turn = view.orbit(600.0, 200.0)
    check(turn.yaw == 90f && turn.pitch == 30f && turn.distance == 5.0)
    check(turn.pivot().distance(Vector3d(2.0, 3.0, 0.0)) < 1e-12)
    val pan = view.pan(10.0, 5.0, 100.0)
    check(abs(pan.x - 3.0) < 1e-12 && abs(pan.y - 3.5) < 1e-12)
    val rolled = view.copy(roll = 90f).pan(10.0, 0.0, 100.0)
    check(abs(rolled.y - 2.0) < 1e-12 && abs(rolled.x - 2.0) < 1e-12)
    val wrapped = view.copy(yaw = 450f)
    check(wrapped.orbit(0.0, 0.0) == wrapped)
    check(view.orbit(0.0, -1e6).pitch == -90f && view.orbit(0.0, 1e6).pitch == 90f)
    check(view.zoom(Double.MAX_VALUE).distance == .06 && view.zoom(-Double.MAX_VALUE).distance == 1e8)
    check(view.orthographic().zoom(Double.MAX_VALUE).height == .001)
    check(view.orthographic().zoom(-Double.MAX_VALUE).height == 1e8)
    for (camera in listOf(view, view.orthographic())) {
        for (amount in listOf(0.0, Double.NaN, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY)) {
            check(camera.zoom(amount) == camera)
            check(camera.orbit(amount, amount) == camera)
            check(camera.pan(5.0, 10.0, amount) == camera)
            check(camera.pan(amount, amount, 1080.0) == camera)
            check(camera.fit(Vector3d(), 9.0, amount) == camera)
        }
    }
    projectedDrags()
}

private fun projectedDrags() {
    val random = Random(1086)
    repeat(512) { i ->
        val width = random.nextInt(480, 3201)
        val height = random.nextInt(320, 1801)
        val pitch = when (i % 5) {
            0 -> -90f
            1 -> 90f
            else -> random.nextDouble(-90.0, 90.0).toFloat()
        }
        val view = SavedView(
            29_999_957.125, -43.25, -29_999_995.375,
            random.nextDouble(-360.0, 360.0).toFloat(), pitch, random.nextDouble(-180.0, 180.0).toFloat(),
            random.nextDouble(1.0, 135.0).toFloat(), random.nextDouble(.1, 500.0),
            if (i % 2 == 0) 0.0 else random.nextDouble(.01, 100.0),
        )
        val dx = random.nextDouble(-100.0, 100.0)
        val dy = random.nextDouble(-100.0, 100.0)
        val target = view.pivot()
        val rotated = view.orbit(dx, dy)
        check(rotated.valid() && rotated.distance == view.distance && rotated.height == view.height)
        check(rotated.pivot().distance(target) < 1e-8)
        check(view.zoom(1.25).pivot().distance(target) < 1e-8)
        val moved = view.pan(dx, dy, height.toDouble())
        check(moved.pan(-dx, -dy, height.toDouble()).pivot().distance(target) < 1e-8)
        val camera = CameraView(width, height, zeroToOne = i % 3 == 0, reverseZ = i % 7 == 0)
        camera.position(view.x, view.y, view.z)
        camera.orientation(Quaternionf().rotationYXZ(
            Math.toRadians(180.0 - view.yaw).toFloat(), Math.toRadians(-view.pitch.toDouble()).toFloat(),
            Math.toRadians(view.roll.toDouble()).toFloat(),
        ))
        if (view.height == 0.0) camera.perspective(view.fov)
        else camera.orthographic((view.height * width / height).toFloat(), view.height.toFloat())
        val pixel = Vector3f()
        val start = Vector3f()
        check(camera.project(target, start))
        camera.position(moved.x, moved.y, moved.z)
        check(camera.project(target, pixel))
        check(abs(pixel.x - start.x - dx) < .06 && abs(pixel.y - start.y - dy) < .06) {
            "Case $i shifted by (${pixel.x - start.x}, ${pixel.y - start.y}) after pan ($dx, $dy) at ${width}x$height, $view"
        }
    }
}
