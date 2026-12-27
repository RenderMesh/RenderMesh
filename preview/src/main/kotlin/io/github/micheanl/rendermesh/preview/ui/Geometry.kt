package io.github.micheanl.rendermesh.preview.ui

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

internal data class Box(val x: Int, val y: Int, val w: Int, val h: Int) {
    val right get() = x + w
    val bottom get() = y + h
    val cx get() = x + w / 2
    val cy get() = y + h / 2
    val empty get() = w <= 0 || h <= 0

    fun contains(px: Double, py: Double) = px >= x && px < right && py >= y && py < bottom
    fun inset(dx: Int, dy: Int = dx) = Box(x + dx, y + dy, w - dx * 2, h - dy * 2)
    fun left(width: Int) = Box(x, y, width, h)
    fun right(width: Int) = Box(right - width, y, width, h)
    fun after(dx: Int) = Box(x + dx, y, w - dx, h)
    fun trim(dx: Int) = left(w - dx)
    fun row(dy: Int, height: Int) = Box(x, y + dy, w, height)
    fun cell(index: Int, count: Int, gap: Int = 2): Box {
        val start = (w + gap) * index / count
        val end = (w + gap) * (index + 1) / count
        return Box(x + start, y, end - start - gap, h)
    }
    fun centeredSquare(requested: Int): Box {
        val side = minOf(requested, w, h).coerceAtLeast(0)
        return Box(cx - side / 2, cy - side / 2, side, side)
    }

    fun scissor(scaleX: Float, scaleY: Float, dx: Float, dy: Float): Box {
        val left = floor(x * scaleX + dx).toInt()
        val top = floor(y * scaleY + dy).toInt()
        return Box(left, top, ceil(right * scaleX + dx).toInt() - left, ceil(bottom * scaleY + dy).toInt() - top)
    }

    fun intersect(other: Box): Box {
        val l = maxOf(x, other.x)
        val t = maxOf(y, other.y)
        return Box(l, t, minOf(right, other.right) - l, minOf(bottom, other.bottom) - t)
    }
}

internal inline fun Box.previewGrid(step: Int, line: (Int, Int, Int, Int, Int) -> Unit) {
    if (empty) return
    for (i in -(w / 2 / step)..(w - 1) / 2 / step) {
        line(cx + i * step, y, 1, h, gridColor(i))
    }
    for (i in -(h / 2 / step)..(h - 1) / 2 / step) {
        line(x, cy + i * step, w, 1, gridColor(i))
    }
}

internal fun gridColor(index: Int) = if (index % 4 == 0) 0xff424242.toInt() else 0xff333333.toInt()

internal class SearchField(box: Box, filled: Boolean) {
    val clear = box.right(if (filled) minOf(box.h, box.w / 3) else 0)
    val target = box.trim(clear.w)
    val icon = target.left(minOf(box.h, target.w / 2))
    val text = target.after(icon.w - 3).trim(3)
}

internal class Column(val bounds: Box, private val offset: Int = 0) {
    var height = 0
        private set
    private var gap = 0
    val rowWidth get() = bounds.w - 2 * INSET

    fun next(size: Int, gap: Int = 2): Box {
        height += this.gap
        val row = bounds.row(height - offset, size)
        height += size
        this.gap = gap
        return row
    }

    fun row(height: Int = 22) = next(height).inset(INSET, 0)
    fun space(size: Int) { height += size }

    companion object {
        const val INSET = 12
        const val FIELD_GAP = 3
        fun field(row: Box, labelWidth: Int) =
            row.after(maxOf((row.w * .34f).roundToInt(), labelWidth + 7).coerceAtMost((row.w - 104).coerceAtLeast(0)))
    }
}

internal class Viewport(
    guiWidth: Int, guiHeight: Int, physicalHeight: Int = guiHeight,
    guiScale: Int = 1, physicalWidth: Int = guiWidth * guiScale,
) {
    private companion object { const val BASE_SCALE = 0.625f }

    private val w = guiWidth.coerceAtLeast(1)
    private val h = guiHeight.coerceAtLeast(1)
    val scale = minOf(BASE_SCALE, w / 768f, h / 432f)
    val width = (w / scale).roundToInt()
    val height = (h / scale).roundToInt()
    val density = scale.toDouble() * guiScale.coerceAtLeast(1)
    val guiUnit = (density / BASE_SCALE).roundToInt().coerceAtLeast(1)
    val pointerScaleX = scale.toDouble() * physicalWidth.coerceAtLeast(1) / w
    val pointerScaleY = scale.toDouble() * physicalHeight.coerceAtLeast(1) / h
    val screen = Box(0, 0, width, height)
    fun logical(value: Double) = value / scale

    fun pixels(box: Box): Box {
        val x = pixel(box.x)
        val y = pixel(box.y)
        return Box(x, y, pixel(box.right) - x, pixel(box.bottom) - y)
    }

    fun pixel(coord: Int) = (coord * density).roundToInt()
    fun span(pixels: Int) = ceil(pixels / density).toInt()

    fun fitText(box: Box, advance: Int, preferred: Int): Int {
        val byWidth = (pixel(box.right) - pixel(box.x)) / advance.coerceAtLeast(1)
        val byHeight = (pixel(box.bottom) - pixel(box.y)) / 9
        return minOf(preferred, byWidth, byHeight).coerceAtLeast(1)
    }

    fun textPixels(requested: Float) = (guiUnit * requested / 1.5f).roundToInt().coerceAtLeast(1)
}

internal class LabelLayout(
    view: Viewport, box: Box, advance: Int, preferred: Int, fit: Boolean, shadow: Boolean,
) {
    val bounds = view.pixels(box)
    private val extra = if (shadow) 1 else 0
    val unit = view.fitText(box, if (fit) advance + extra else 0, preferred)
    val scale = minOf(unit.toFloat(), bounds.h.coerceAtLeast(1).toFloat() / (8 + extra))
    val capacity = (floor(bounds.w / scale).toInt() - extra).coerceAtLeast(0)
    val width = ceil((minOf(advance, capacity) + extra) * scale).toInt()
    val height = ((8 + extra) * scale).roundToInt()
    val top = bounds.y + (bounds.h - height) / 2
    val overflow = (ceil((advance + extra) * scale).toInt() - bounds.w).coerceAtLeast(0)
}

internal class ScrollState {
    var offset = 0
        private set
    var limit = 0
        private set
    var visible = 0
        private set
    fun measure(content: Int, visible: Int) {
        this.visible = visible
        limit = (content - visible).coerceAtLeast(0)
        move(offset)
    }
    fun move(value: Int) { offset = value.coerceIn(0, limit) }
    fun page(direction: Int, overlap: Int = 1) = move(offset + (visible - overlap).coerceAtLeast(1) * direction)
    fun reset() { offset = 0 }
    fun reveal(index: Int, page: Int) {
        move(offset.coerceIn((index - page + 1).coerceAtLeast(0), index.coerceAtLeast(0)))
    }
}
