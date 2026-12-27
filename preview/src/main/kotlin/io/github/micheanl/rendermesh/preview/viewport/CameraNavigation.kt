package io.github.micheanl.rendermesh.preview.viewport

import io.github.micheanl.rendermesh.preview.commands.*
import io.github.micheanl.rendermesh.preview.ui.Box
import kotlin.math.abs
import kotlin.math.tan
import org.joml.Vector3d
import org.joml.Vector3dc

internal class CameraBounds {
    private val low = Vector3d(Double.POSITIVE_INFINITY)
    private val high = Vector3d(Double.NEGATIVE_INFINITY)
    val empty get() = low.x > high.x
    val center get() = Vector3d(low).lerp(high, .5)

    fun include(min: Vector3dc, max: Vector3dc) {
        if (!min.isFinite || !max.isFinite || min.x() > max.x() || min.y() > max.y() || min.z() > max.z()) return
        low.min(min)
        high.max(max)
    }

    fun fit(view: SavedView, viewport: Box, area: Box): SavedView {
        if (empty || area.empty || viewport.empty) return view
        val focus = center
        val half = Vector3d(high).sub(focus)
        val rotation = view.orientation().conjugate()
        val focal = viewport.h / (2.0 * tan(Math.toRadians(view.fov.toDouble()) * .5))
        val dx = area.cx - viewport.cx.toDouble()
        val dy = area.cy - viewport.cy.toDouble()
        val width = area.w * .42
        val height = area.h * .42
        var depth = .15
        var span = .1
        val corner = Vector3d()
        for (i in 0..7) {
            corner.set(if (i and 1 == 0) half.x else -half.x,
                if (i and 2 == 0) half.y else -half.y, if (i and 4 == 0) half.z else -half.z)
            rotation.transform(corner)
            val x = abs(focal * corner.x + dx * corner.z) / width
            val y = abs(focal * corner.y - dy * corner.z) / height
            depth = maxOf(depth, corner.z + maxOf(.07, x, y))
            span = maxOf(span, viewport.h * maxOf(abs(corner.x) / width, abs(corner.y) / height))
        }
        val framed = view.aim(focus, depth)
        val lens = if (view.height == 0.0) framed else framed.copy(height = span.coerceAtMost(1e8))
        return lens.pan(dx, dy, viewport.h.toDouble())
    }
}

internal class Orbit(view: SavedView, private val target: Vector3d) {
    private val offset = view.orientation().transformInverse(Vector3d(view.x, view.y, view.z).sub(target))
    val inFront get() = offset.z >= .06
    val origin = view.copy(distance = offset.z.coerceIn(.06, 1e8))

    private fun place(view: SavedView, displacement: Vector3d): SavedView {
        val eye = view.orientation().transform(displacement).add(target)
        return view.copy(x = eye.x, y = eye.y, z = eye.z)
    }

    fun turn(dx: Double, dy: Double): SavedView {
        val rotated = origin.orbit(dx, dy)
        if (rotated === origin) return origin
        return place(rotated, Vector3d(offset))
    }

    fun zoom(amount: Double): SavedView {
        val next = origin.zoom(amount)
        val ratio = if (origin.height > 0.0) next.height / origin.height else next.distance / origin.distance
        if (ratio == 1.0) return origin
        return place(next, Vector3d(offset.x * ratio, offset.y * ratio, next.distance))
    }
}

internal enum class CameraAction { ORBIT, PAN, ZOOM }
internal enum class CameraButton { LEFT, MIDDLE, RIGHT }

internal class CameraNavigation {
    var tool: CameraAction? = null
        private set
    private var selected = emptySet<Long>()
    private var manualFlight = false
    val autoOrbit get() = !manualFlight && selected.isNotEmpty()

    fun select(ids: Set<Long>) {
        if (ids == selected) return
        selected = ids
        reset()
    }

    fun toggle(action: CameraAction) {
        manualFlight = false
        tool = action.takeUnless { it == tool }
    }

    fun reset() {
        tool = null
        manualFlight = false
    }

    fun free() {
        tool = null
        manualFlight = true
    }

    fun action(button: CameraButton, detached: Boolean): CameraAction? = when (button) {
        CameraButton.LEFT -> tool
        CameraButton.MIDDLE -> if (detached || autoOrbit) CameraAction.PAN else null
        CameraButton.RIGHT -> if (detached || autoOrbit) CameraAction.ORBIT else null
    }
}

internal class CameraSamples {
    private var saved: SavedView? = null
    private var pending: SavedView? = null
    private var changed = 0L

    fun recorded(view: SavedView?) {
        saved = view
        pending = null
    }

    fun due(view: SavedView, now: Long): Boolean {
        if (pending != view) {
            pending = view
            changed = now
        }
        return saved != view && now - changed >= 180_000_000L
    }
}
