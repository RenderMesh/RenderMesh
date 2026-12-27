package io.github.micheanl.rendermesh.preview.ui

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

private fun moved(dx: Double, dy: Double) = abs(dx) + abs(dy) >= 3

internal class ViewportPress(val x: Double, val y: Double) {
    var canOpenMenu = true
        private set

    fun navigate() {
        canOpenMenu = false
    }

    fun drag(mx: Double, my: Double): Boolean {
        if (moved(mx - x, my - y)) navigate()
        return !canOpenMenu
    }
}

internal class DragDistance(private var previous: Double) {
    private var distance = 0.0

    fun update(value: Double, fine: Boolean, angular: Boolean = false): Double {
        val delta = value - previous
        previous = value
        val step = if (angular) atan2(sin(delta), cos(delta)) else delta
        distance += if (fine) step / 10.0 else step
        return distance
    }
}

internal class Drag(
    val startX: Double, val startY: Double, private val fallback: (() -> Unit)? = null,
    private val update: (Double, Double, Boolean) -> Unit,
) {
    private var active = fallback == null
    fun move(x: Double, y: Double, fine: Boolean) {
        if (!active && moved(x - startX, y - startY)) active = true
        if (active) update(x, y, fine)
    }
    private var drop: ((Double, Double) -> Unit)? = null
    fun onRelease(action: (Double, Double) -> Unit): Drag = apply { drop = action }
    fun finish(x: Double = startX, y: Double = startY) {
        if (!active) fallback?.invoke() else drop?.invoke(x, y)
    }
}

internal class Interaction {
    class Target(val id: String, val description: String, val action: () -> Unit)

    private val targets = ArrayList<Target>()
    private val adjustments = HashMap<String, (Int) -> Unit>()
    var focus: String? = null
        private set
    var description = ""
        private set
    var drag: Drag? = null
    var popupAnchor: Box? = null
    var pressed: String? = null
    var control = false
    var shift = false
    var alt = false
    var doubleClick = false
    var hover: String? = null
        private set
    private var since = 0L
    private var previous: String? = null
    private var rollingLabel = ""
    private var rollingArea: Box? = null
    private var rollingSince = 0L

    fun labelOffset(label: String, area: Box, overflow: Int, now: Long = System.nanoTime()): Int {
        if (rollingLabel != label || rollingArea != area) {
            rollingLabel = label
            rollingArea = area
            rollingSince = now
        }
        val time = ((now - rollingSince) / 1_000_000L - 550L).coerceAtLeast(0L)
        val duration = overflow * 32L
        val phase = time % (2L * duration + 1600L)
        return (minOf(phase, 2L * duration + 800L - phase) / 32).toInt().coerceIn(0, overflow)
    }

    fun stopRolling() {
        rollingLabel = ""
        rollingArea = null
    }
    val showTip get() = drag == null && pressed == null && System.nanoTime() - since >= 900_000_000L

    fun begin() {
        targets.clear()
        adjustments.clear()
    }

    fun adjust(id: String, change: (Int) -> Unit) {
        adjustments[id] = change
    }

    fun adjust(direction: Int): Boolean {
        val change = adjustments[focus] ?: return false
        change(direction)
        return true
    }
    fun register(id: String, description: String, action: () -> Unit) {
        targets.add(Target(id, description, action))
    }
    fun pointer(id: String?, now: Long = System.nanoTime()) {
        if (id != hover) {
            previous = hover
            since = now
            hover = id
        }
    }

    fun hoverAlpha(id: String, now: Long = System.nanoTime()): Int {
        if (id != hover && id != previous) return 0
        val alpha = (easeOut(now - since, 100_000_000L) * 30).toInt()
        return if (id == hover) alpha else 30 - alpha
    }
    fun next(reverse: Boolean) {
        if (targets.isEmpty()) return clear()
        val at = targets.indexOfFirst { it.id == focus }
        val i = if (at < 0 && reverse) targets.lastIndex else Math.floorMod(at + if (reverse) -1 else 1, targets.size)
        focus = targets[i].id
        description = targets[i].description
    }
    fun activate(): Boolean {
        val target = targets.firstOrNull { it.id == focus } ?: return false
        target.action()
        return true
    }
    fun clear() {
        focus = null
        description = ""
    }
    fun cancel() {
        stopRolling()
        drag = null
        doubleClick = false
        pressed = null
        clear()
        pointer(null)
    }
}
