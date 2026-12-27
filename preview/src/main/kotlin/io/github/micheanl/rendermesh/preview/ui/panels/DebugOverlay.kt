package io.github.micheanl.rendermesh.preview.ui.panels

import io.github.micheanl.rendermesh.animation.Pose
import io.github.micheanl.rendermesh.camera.CameraView
import io.github.micheanl.rendermesh.preview.editor.EditorScreen
import io.github.micheanl.rendermesh.preview.ui.*
import io.github.micheanl.rendermesh.preview.viewport.SurfaceInstance
import org.joml.Matrix4f
import org.joml.Vector3d
import org.joml.Vector4f

internal class DebugOverlay(val editor: EditorScreen) {
    private val enabled = mutableSetOf<String>()
    private val start = Vector4f()
    private val end = Vector4f()
    private val a = Vector3d()
    private val b = Vector3d()
    private val d = Vector3d()
    private val center = Vector3d()
    private val transform = Matrix4f()

    fun shown(name: String) = name in enabled

    fun set(args: List<String>): String = debugLayers(enabled, args)

    fun draw(c: EditorCanvas, camera: CameraView) {
        if (enabled.isEmpty() || c.g == null) return
        val scene = editor.scene
        val id = if (scene.previewing) scene.primary else editor.draft?.id ?: scene.primary
        val model = id?.let(scene::model)?.takeUnless { it.isClosed }
        val mesh = model?.mesh
        val surface = id?.let(scene::surface)
        if (surface != null && mesh != null && scene.item(id)?.enabled == true) {
            if ("bounds" in enabled) {
                for (i in 0..7) {
                    a.set(if (i and 1 == 0) surface.min.x else surface.max.x,
                        if (i and 2 == 0) surface.min.y else surface.max.y,
                        if (i and 4 == 0) surface.min.z else surface.max.z)
                    for (axis in 0..2) if (i and (1 shl axis) == 0) {
                        b.set(a).setComponent(axis, surface.max[axis])
                        line(c, camera, a, b, 1.5f, 0xefffffff.toInt())
                    }
                }
            }
            if ("bones" in enabled) scene.debugPose(id)?.let { bones(c, camera, surface, it) }
            val wire = "wire" in enabled
            val normals = "normals" in enabled
            if (wire || normals) {
                val length = surface.max.distance(surface.min) * .035
                debugSample(mesh.triangleCount) { face ->
                    surface.tree.triangle(face, a, b, d)
                    surface.pose.transformPosition(a)
                    surface.pose.transformPosition(b)
                    surface.pose.transformPosition(d)
                    if (wire) {
                        line(c, camera, a, b)
                        line(c, camera, b, d)
                        line(c, camera, d, a)
                    }
                    if (normals) {
                        center.set(a).add(b).add(d).div(3.0)
                        b.sub(a).cross(d.sub(a))
                        if (b.lengthSquared() > 0.0) {
                            b.normalize(length).add(center)
                            line(c, camera, center, b, 2f, -1)
                        }
                    }
                }
            }
        }
        if ("stats" in enabled) {
            val view = editor.layout.cameraArea
            val fps = scene.client.fps
            val full = tr("debug.stats", fps, scene.entries.size, mesh?.vertexCount ?: 0, mesh?.triangleCount ?: 0)
            val text = if (c.widthOf(full) + 36 <= view.w) full else "$fps FPS"
            val box = debugStatsBox(view, c.widthOf(text))
            c.panelSurface(box)
            c.caption(text, box.panelInset().inset(4, 0), fit = true)
        }
    }

    private fun bones(c: EditorCanvas, camera: CameraView, surface: SurfaceInstance, pose: Pose) {
        fun joint(index: Int, point: Vector3d) {
            pose.jointTransform(index, transform)
            surface.pose.transformPosition(point.set(transform.m30().toDouble(), transform.m31().toDouble(), transform.m32().toDouble()))
        }
        debugSample(pose.skeleton.size) { index ->
            joint(index, a)
            val parent = pose.skeleton.joints[index].parent
            if (parent >= 0) {
                joint(parent, b)
                line(c, camera, a, b, 4f, 0xcc101010.toInt())
                line(c, camera, a, b, 2f, -1)
            }
            project(camera, a, start)
            if (clipDebugLine(start, end.set(start), camera.zeroToOne)) {
                val x = ((1 + start.x / start.w) * c.width * .5).toInt()
                val y = ((1 - start.y / start.w) * c.height * .5).toInt()
                c.rect(x - 3, y - 3, 6, 6, 0xff101010.toInt())
                c.rect(x - 2, y - 2, 4, 4, -1)
            }
        }
    }

    private fun project(camera: CameraView, world: Vector3d, out: Vector4f) {
        val eye = camera.position
        camera.projectionView.transform(out.set((world.x - eye.x()).toFloat(), (world.y - eye.y()).toFloat(),
            (world.z - eye.z()).toFloat(), 1f))
    }

    private fun line(c: EditorCanvas, camera: CameraView, p: Vector3d, q: Vector3d, width: Float = 1f, color: Int = 0x9ed8d8d8.toInt()) {
        project(camera, p, start)
        project(camera, q, end)
        if (!clipDebugLine(start, end, camera.zeroToOne)) return
        c.line((1 + start.x / start.w) * c.width * .5, (1 - start.y / start.w) * c.height * .5,
            (1 + end.x / end.w) * c.width * .5, (1 - end.y / end.w) * c.height * .5, width, color)
    }
}

internal fun debugStatsBox(view: Box, textWidth: Int): Box {
    val available = view.inset(10)
    return available.right(minOf(textWidth + 16, available.w)).row(0, minOf(MenuStyle.INSETS + 24, available.h))
}

internal fun debugLayers(enabled: MutableSet<String>, args: List<String>): String {
    val name = args.firstOrNull()?.lowercase()
    if (name == "off" && args.size == 1) {
        enabled.clear()
        return tr("debug.off")
    }
    require(name != null && name in listOf("stats", "bounds", "bones", "normals", "wire") && args.size <= 2) {
        tr("console.arguments", "debug")
    }
    val on = when (args.getOrNull(1)?.lowercase()) {
        null -> name !in enabled
        "on" -> true
        "off" -> false
        else -> throw IllegalArgumentException(tr("console.arguments", "debug"))
    }
    if (on) enabled.add(name) else enabled.remove(name)
    return tr(if (on) "debug.enabled" else "debug.disabled", name)
}

internal inline fun debugSample(count: Int, visit: (Int) -> Unit) {
    val limit = minOf(128, count)
    repeat(limit) { visit((it.toLong() * count / limit).toInt()) }
}

internal fun clipDebugLine(a: Vector4f, b: Vector4f, zeroToOne: Boolean): Boolean {
    if (!a.isFinite || !b.isFinite) return false
    fun distance(v: Vector4f, plane: Int) = when (plane) {
        0 -> v.w + v.x
        1 -> v.w - v.x
        2 -> v.w + v.y
        3 -> v.w - v.y
        4 -> if (zeroToOne) v.z else v.w + v.z
        else -> v.w - v.z
    }
    for (plane in 0..5) {
        val from = distance(a, plane)
        val to = distance(b, plane)
        if (from < 0f && to < 0f) return false
        if (from < 0f) a.lerp(b, from / (from - to))
        else if (to < 0f) b.lerp(a, to / (to - from))
    }
    return a.w > 0f && b.w > 0f && a.isFinite && b.isFinite
}
