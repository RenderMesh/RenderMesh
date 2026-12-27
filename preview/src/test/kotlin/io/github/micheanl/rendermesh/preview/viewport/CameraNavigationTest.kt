package io.github.micheanl.rendermesh.preview.viewport

import io.github.micheanl.rendermesh.camera.CameraView
import io.github.micheanl.rendermesh.preview.commands.*
import io.github.micheanl.rendermesh.preview.ui.*
import kotlin.math.abs
import kotlin.random.Random
import org.joml.Quaternionf
import org.joml.Vector3d
import org.joml.Vector3f

internal fun viewportCameraTest() {
    cameraRouting()
    val random = Random(419)
    for (page in listOf(Page.SCENE, Page.TREE, Page.INSPECTOR, Page.RENDER)) {
        val layout = EditorLayout(Viewport(1280, 800))
        layout.show(page)
        val room = layout.cameraArea
        check(room.intersect(layout.content).empty)
        repeat(64) { index ->
            val base = SavedView(0.0, 0.0, 0.0, random.nextFloat() * 360f,
                if (index % 3 == 0) 90f else random.nextFloat() * 180f - 90f, random.nextFloat() * 360f,
                fov = 10f + random.nextFloat() * 125f, height = if (index % 2 == 0) 0.0 else 1.0)
            val min = Vector3d(29_999_990.0, 64.0, -28_000_000.0)
            val max = Vector3d(min).add(8.0, 1.0, 2.0)
            val bounds = CameraBounds()
            bounds.include(min, Vector3d(min).add(.5, .5, .5))
            bounds.include(Vector3d(max).sub(.5, .5, .5), max)
            val target = bounds.center
            check(target == Vector3d(29_999_994.0, 64.5, -27_999_999.0))
            val fitted = bounds.fit(base, layout.viewport, room)
            val pixel = fitted.screenPosition(target, layout.viewport)
            check(abs(pixel.x - room.cx) < .01 && abs(pixel.y - room.cy) < .01)
            for (x in listOf(min.x, max.x)) for (y in listOf(min.y, max.y)) for (z in listOf(min.z, max.z)) {
                val corner = fitted.screenPosition(Vector3d(x, y, z), layout.viewport)
                check(room.contains(corner.x.toDouble(), corner.y.toDouble()))
            }
            val shifted = fitted.pan(31.0, -45.0, layout.viewport.h.toDouble())
            val orbit = Orbit(shifted, target)
            val turned = orbit.turn(850.0, -245.0)
            val zoomed = Orbit(turned, target).zoom(2.0)
            for (camera in listOf(turned, zoomed)) {
                val point = camera.screenPosition(target, layout.viewport)
                check(abs(point.x - pixel.x - 31) < .02 && abs(point.y - pixel.y + 45) < .02)
            }
            check(abs(Vector3d(shifted.x, shifted.y, shifted.z).distance(target) -
                Vector3d(turned.x, turned.y, turned.z).distance(target)) < 1e-7)
        }
    }
}

private fun SavedView.screenPosition(point: Vector3d, area: Box): Vector3f {
    val camera = CameraView(area.w, area.h)
    camera.position(x, y, z)
    camera.orientation(Quaternionf().rotationYXZ(Math.toRadians(180.0 - yaw).toFloat(),
        Math.toRadians(-pitch.toDouble()).toFloat(), Math.toRadians(roll.toDouble()).toFloat()))
    if (height == 0.0) camera.perspective(fov)
    else camera.orthographic((height * area.w / area.h).toFloat(), height.toFloat())
    return Vector3f().also { check(camera.project(point, it)) { "Point $point outside $this" } }
}

private fun cameraRouting() {
    val navigation = CameraNavigation()
    check(navigation.action(CameraButton.RIGHT, false) == null)
    navigation.select(setOf(7L))
    check(navigation.action(CameraButton.RIGHT, false) == CameraAction.ORBIT)
    check(navigation.action(CameraButton.MIDDLE, false) == CameraAction.PAN)
    check(navigation.action(CameraButton.LEFT, false) == null)
    navigation.toggle(CameraAction.ZOOM)
    check(navigation.action(CameraButton.LEFT, false) == CameraAction.ZOOM)
    navigation.free()
    check(navigation.action(CameraButton.RIGHT, false) == null)
    check(navigation.action(CameraButton.LEFT, false) == null)
    navigation.select(setOf(7L))
    check(navigation.action(CameraButton.RIGHT, false) == null)
    navigation.select(setOf(7L, 9L))
    check(navigation.action(CameraButton.RIGHT, false) == CameraAction.ORBIT)
    navigation.select(emptySet())
    check(navigation.action(CameraButton.RIGHT, true) == CameraAction.ORBIT)
    val samples = CameraSamples()
    val pose = SavedView(0.0, 0.0, 0.0, 0f, 0f)
    samples.recorded(pose)
    repeat(100) { check(!samples.due(pose.copy(x = it.toDouble()), it * 10_000_000L)) }
    check(samples.due(pose.copy(x = 99.0), 1_300_000_000L))
    samples.recorded(pose.copy(x = 99.0))
    check(!samples.due(pose.copy(x = 99.0), 1_600_000_000L))
}
