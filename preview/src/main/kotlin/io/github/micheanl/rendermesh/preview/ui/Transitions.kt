package io.github.micheanl.rendermesh.preview.ui

import io.github.micheanl.rendermesh.preview.library.DrawerMotion
import kotlin.math.roundToInt

internal fun easeOut(elapsed: Long, duration: Long): Float {
    val left = 1f - (elapsed.toDouble() / duration).coerceIn(0.0, 1.0).toFloat()
    return 1f - left * left * left
}

internal class DockMotion {
    private val slide = DrawerMotion()
    private var pageStart: Long? = null
    var leaving = false
        private set

    fun enter(now: Long, switch: Boolean) {
        if (!switch || leaving) slide.open(now)
        pageStart = if (switch && !leaving) now else null
        leaving = false
    }

    fun dismiss(now: Long) {
        if (leaving) return
        slide.close(now)
        leaving = true
    }

    fun dismissed(now: Long) = leaving && slide.progress(now) == 0.0
    fun offset(width: Int, now: Long) = ((slide.progress(now) - 1.0) * width).roundToInt()
    fun pageOffset(now: Long) = pageStart?.let { ((1f - easeOut(now - it, 130_000_000L)) * 12).roundToInt() } ?: 0
}

internal fun EditorCanvas.slide(box: Box, dx: Int, dy: Int = 0, draw: () -> Unit) {
    if (dx == 0 && dy == 0) return draw()
    block(box)
    val graphics = g ?: return
    clipped(box) {
        val original = interactive
        val pose = graphics.pose()
        pose.pushMatrix()
        try {
            interactive = false
            pose.translate(dx.toFloat(), dy.toFloat())
            draw()
        } finally {
            pose.popMatrix()
            interactive = original
        }
    }
}

internal fun Box.revealFrom(anchor: Box, elapsed: Long): Box {
    val fraction = easeOut(elapsed, 120_000_000L)
    val height = (h * fraction).roundToInt()
    val width = (w * fraction).roundToInt()
    return when {
        x >= anchor.right -> left(width)
        right <= anchor.x -> right(width)
        bottom <= anchor.y -> row(h - height, height)
        else -> row(0, height)
    }
}

internal fun EditorCanvas.reveal(frame: Box, anchor: Box, since: Long, draw: () -> Unit) {
    val visible = frame.revealFrom(anchor, System.nanoTime() - since)
    if (visible == frame || keyboard) draw() else clipped(visible, draw)
}

internal fun EditorCanvas.hoverGlow(id: String, area: Box) {
    val alpha = state.hoverAlpha(id)
    if (alpha > 0) fill(area.inset(2), (alpha shl 24) or 0xffffff)
}
