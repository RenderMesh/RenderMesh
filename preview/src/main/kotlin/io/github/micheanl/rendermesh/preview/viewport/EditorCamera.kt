package io.github.micheanl.rendermesh.preview.viewport

import com.mojang.blaze3d.systems.RenderSystem
import io.github.micheanl.rendermesh.camera.GameCamera
import io.github.micheanl.rendermesh.compat.ShaderLoaders
import io.github.micheanl.rendermesh.preview.commands.*
import io.github.micheanl.rendermesh.preview.editor.EditorScreen
import io.github.micheanl.rendermesh.preview.ui.tr
import kotlin.math.atan
import org.joml.Matrix4f
import org.joml.Matrix4x3d
import org.joml.Vector3d
import org.joml.Vector3f

internal fun orthoProjection(
    out: Matrix4f, width: Float, height: Float, far: Float, reverse: Boolean, zeroToOne: Boolean, culling: Boolean,
) {
    val guard = if (culling) maxOf(16f, far * 1e-6f) else 0f
    val w = maxOf(width / 2f, guard)
    val h = maxOf(height / 2f, guard)
    val near = if (culling) -guard else 0.05f
    out.setOrtho(-w, w, -h, h, if (reverse) far else near, if (reverse) near else far, zeroToOne)
}

internal class EditorCamera(private val editor: EditorScreen) : AutoCloseable {
    private val scene get() = editor.scene
    private val client get() = scene.client
    private val aspect get() = client.window.width.coerceAtLeast(1).toDouble() / client.window.height.coerceAtLeast(1)
    private var view: SavedView? = null
    private var control: AutoCloseable? = null
    val navigation = CameraNavigation()
    val samples = CameraSamples()
    val active get() = view != null || scene.cameraIndex >= 0
    private val effective get() = scene.review?.view?.camera ?: view
    val orthographic get() = scene.modelLens?.let { it.projection.m33() == 1f } ?: ((effective?.height ?: 0.0) > 0.0)
    private var gesture: Gesture? = null
    val dragging get() = gesture != null
    val action get() = gesture?.action ?: navigation.tool

    private class Gesture(
        val button: CameraButton, val action: CameraAction, val orbit: Orbit,
        val previous: SavedView?, val model: Int,
    ) {
        var dx = 0.0
        var dy = 0.0
    }

    fun current(): SavedView {
        if (scene.cameraIndex < 0) view?.let { return it }
        val camera = client.gameRenderer.mainCamera()
        val p = camera.position()
        val roll = Math.toDegrees(camera.rotation().getEulerAnglesYXZ(Vector3f()).z.toDouble()).toFloat()
        val height = scene.modelLens?.projection?.takeIf { it.m33() == 1f }?.let { 2.0 / it.m11() } ?: 0.0
        return SavedView(p.x, p.y, p.z, camera.yRot(), camera.xRot(), roll, camera.fov.coerceIn(1f, 135f), height = height)
    }

    fun syncControl() {
        if (view == null && scene.review == null) {
            control?.close()
            control = null
            return
        }
        if (control != null) return
        control = GameCamera.modify {
            if (client.gui.screen() !== editor || client.level !== scene.level ||
                camera !== client.gameRenderer.mainCamera() || scene.modelLens != null) return@modify
            val state = effective ?: return@modify
            position(state.x, state.y, state.z)
            yaw = state.yaw
            pitch = state.pitch
            roll = state.roll
            fov = state.fov
            detached = true
        }
    }

    private fun use(next: SavedView) {
        require(next.valid()) { tr("previewworld.camera_unavailable") }
        if (view == null) editor.releaseFlight()
        if (scene.cameraIndex >= 0) scene.resetCamera()
        view = next
        syncControl()
    }

    private fun selection(): CameraBounds {
        val bounds = CameraBounds()
        for (id in scene.selection) {
            val item = scene.item(id) ?: continue
            val surface = scene.surface(id)?.takeIf { scene.ready(item) }
            if (surface != null) bounds.include(surface.min, surface.max)
            else {
                val pose = editor.poses.display(item).pose(Matrix4x3d())
                val min = Vector3d()
                val max = Vector3d()
                pose.transformAab(-.5, -.5, -.5, .5, .5, .5, min, max)
                bounds.include(min, max)
            }
        }
        return bounds
    }

    private fun frame(from: SavedView) = selection().fit(from, editor.layout.viewport, editor.layout.cameraArea)

    fun focus() {
        require(scene.selection.isNotEmpty()) { tr("console.select") }
        navigation.reset()
        use(frame(current()))
        editor.recordView()
    }

    private fun orbit(): Orbit {
        val from = current()
        val bounds = selection()
        if (bounds.empty) return Orbit(from, from.pivot())
        val target = bounds.center
        val orbit = Orbit(from, target)
        return if (orbit.inFront) orbit else Orbit(bounds.fit(from, editor.layout.viewport, editor.layout.cameraArea), target)
    }

    fun set(mode: String) {
        navigation.reset()
        when (mode.lowercase()) {
            "free" -> free()
            "orbit" -> {
                require(scene.selection.isNotEmpty()) { tr("console.select") }
                use(orbit().origin)
            }
            "next" -> {
                require(scene.primary?.let(scene::model)?.cameras?.isNotEmpty() == true) { tr("previewworld.camera_unavailable") }
                editor.releaseFlight()
                release()
                scene.cycleCamera()
            }
            "ortho" -> use(orbit().origin.orthographic())
            "perspective" -> use(current().perspective())
            "front", "side", "top" -> {
                val old = current()
                val next = old.orthographic().copy(yaw = if (mode.equals("side", true)) 90f else 180f,
                    pitch = if (mode.equals("top", true)) 90f else 0f, roll = 0f)
                use(if (scene.selection.isNotEmpty()) frame(next) else next.aim(old.pivot(), old.distance))
            }
            else -> throw IllegalArgumentException(tr("editorcamera.mode", mode))
        }
        if (view != null) editor.recordView()
    }

    fun bookmark(action: String, name: String) {
        require(name.isNotBlank() && name.length <= 64 && name.none { it.isISOControl() }) { tr("editorcamera.name") }
        val saved = scene.settings.bookmarks
        if (action == "save") {
            val value = current()
            require(value.valid()) { tr("previewworld.camera_unavailable") }
            scene.configure(scene.settings.copy(bookmarks = saved + (name to value)))
            return
        }
        val value = requireNotNull(saved[name]) { tr("editorcamera.missing", name) }
        when (action) {
            "load" -> {
                navigation.reset()
                use(value)
                editor.recordView()
            }
            "delete" -> scene.configure(scene.settings.copy(bookmarks = saved - name))
            else -> throw IllegalArgumentException(tr("editorcamera.action", action))
        }
    }

    fun zoom(amount: Double): Boolean {
        if (!amount.isFinite() || amount == 0.0 || !active && !navigation.autoOrbit) return false
        use(orbit().zoom(amount))
        return true
    }

    fun begin(button: CameraButton): Boolean {
        val action = navigation.action(button, active) ?: return false
        gesture = Gesture(button, action, orbit(), view, scene.cameraIndex)
        editor.releaseFlight()
        return true
    }

    fun drag(dx: Double, dy: Double, fine: Boolean) {
        val move = gesture ?: return
        val speed = if (fine) .15 else 1.0
        move.dx += dx * speed
        move.dy += dy * speed
        val orbit = move.orbit
        use(when (move.action) {
            CameraAction.ORBIT -> orbit.turn(move.dx, move.dy)
            CameraAction.PAN -> orbit.origin.pan(move.dx, move.dy, editor.layout.viewport.h.toDouble())
            CameraAction.ZOOM -> orbit.zoom(-move.dy / 12.0)
        })
    }

    fun finish(button: CameraButton? = null, cancel: Boolean = false): Boolean {
        val move = gesture ?: return false
        if (button != null && move.button != button) return false
        gesture = null
        if (cancel) {
            view = move.previous
            if (move.model >= 0) scene.useCamera(move.model)
            syncControl()
        } else editor.recordView()
        return true
    }

    fun free() {
        close()
        navigation.free()
    }

    fun projection(out: Matrix4f, far: Float, culling: Boolean): Boolean {
        val lens = scene.modelLens
        val state = effective
        if (lens == null && state == null) return false
        val reverse = !culling && (ShaderLoaders.active?.reverseZ ?: true)
        val zeroToOne = !culling && RenderSystem.getDevice().deviceInfo.isZZeroToOne
        val aspect = aspect.toFloat()
        if (lens != null) {
            if (!orthographic) return false
            if (!culling) {
                lens.projectionMatrix(out, zeroToOne, reverse)
                return true
            }
        }
        val depth = maxOf(far, (state?.distance ?: 0.0).toFloat() * 3f)
        if (orthographic) {
            val height = lens?.let { 2f / it.projection.m11() } ?: checkNotNull(state).height.toFloat()
            val width = lens?.let { 2f / it.projection.m00() } ?: height * aspect
            orthoProjection(out, width, height, depth, reverse, zeroToOne, culling)
        } else {
            val fov = Math.toRadians(checkNotNull(state).fov.toDouble()).toFloat()
            val visible = if (culling) maxOf(fov, 2f * atan(64f / depth / minOf(aspect, 1f))) else fov
            out.setPerspective(visible, aspect, if (reverse) depth else 0.05f, if (reverse) 0.05f else depth, zeroToOne)
        }
        return true
    }

    private fun release() {
        control?.close()
        control = null
        view = null
    }

    override fun close() {
        gesture = null
        navigation.reset()
        release()
        scene.resetCamera()
    }
}
