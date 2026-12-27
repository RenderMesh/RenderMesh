package io.github.micheanl.rendermesh.preview.ui

import com.mojang.blaze3d.platform.InputConstants.*
import kotlin.math.roundToInt
import net.minecraft.client.gui.Font
import net.minecraft.client.input.CharacterEvent
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.PreeditEvent
import top.fifthlight.combine.core.paint.Color
import top.fifthlight.combine.core.paint.Colors
import top.fifthlight.combine.theme.blackstone.BlackstoneTheme
import top.fifthlight.data.Offset
import top.fifthlight.data.Size

internal class ColorPickerLayout(view: Viewport, anchor: Box) {
    private val gap = 10
    private val room = view.height - 12 - MenuStyle.INSETS - 3 * gap
    private val row = (view.span(10) + 10).coerceIn(28, minOf(56, (room - 54) / 7))
    private val square = maxOf(144, 3 * (row + 18))
    private val desired = square + 12 + maxOf(222, square * 3 / 2) + 2 * (MenuStyle.BORDER + 6)
    private val width = minOf(desired, (maxOf(view.width - anchor.right, anchor.x) - 12).coerceAtLeast(square + 140))
    private val height = MenuStyle.INSETS + square + 4 * row + 3 * gap
    private val left = when {
        anchor.right + width + 12 <= view.width -> anchor.right + 6
        anchor.x >= width + 12 -> anchor.x - width - 6
        view.width - anchor.right >= anchor.x -> view.width - width - 6
        else -> 6
    }
    val frame = Box(left.coerceIn(6, view.width - width - 6), anchor.y.coerceIn(6, view.height - height - 6), width, height)
    private val inner = frame.panelInset().inset(6, gap / 2)
    val plane = inner.left(square).row(0, square)
    private val controls = inner.after(square + 12)
    private val step = square / 3
    fun channel(i: Int) = controls.row(i * step, step - 24)
    fun slider(i: Int) = controls.row((i + 1) * step - 24, 24)
    private val lower = square + gap
    val hex = inner.left(square).row(lower, row)
    private val samples = hex.row(row + 6, row - 3)
    val original = samples.cell(0, 2, 6)
    val current = samples.cell(1, 2, 6)
    val originalLabel = original.row(samples.h, row - 3)
    val currentLabel = current.row(samples.h, row - 3)
    private val grid = controls.row(lower, 3 * row)
    fun chip(i: Int): Box {
        val top = (grid.h + 2) * (i / 4) / 4
        val bottom = (grid.h + 2) * (i / 4 + 1) / 4 - 2
        return grid.row(top, bottom - top).cell(i % 4, 4, 2)
    }
    private val footer = inner.row(inner.h - row, row)
    val reset = footer.left(square)
    val cancel = footer.after(square + 12).cell(0, 2, 6)
    val apply = footer.after(square + 12).cell(1, 2, 6)
}

internal val paletteColors = listOf(
    0xfed83d, 0x80c71f, 0x3ab3da, 0xf38baa,
    0xf9801d, 0x5e7c16, 0x169c9c, 0xc74ebd,
    0xb02e26, 0x835432, 0x3c44aa, 0x8932b8,
    0xf9fffe, 0x9d9d97, 0x474f52, 0x1d1d21,
)

private fun hexCode(rgb: Int) = "#" + rgb.toString(16).uppercase().padStart(6, '0')

private val paletteLabels = paletteColors.map(::hexCode)
private const val OPAQUE = -0x1000000
private val spectrum = intArrayOf(0xff0000, 0xffff00, 0x00ff00, 0x00ffff, 0x0000ff, 0xff00ff, 0xff0000)

internal class PaletteColor(initial: Int) {
    val original = initial and 0xffffff
    private val hsv = FloatArray(3)
    val hue get() = hsv[0]
    val saturation get() = hsv[1]
    val value get() = hsv[2]
    var rgb = original
        private set
    var valid = true
        private set
    val hex get() = hexCode(rgb)

    init {
        select(original)
    }

    fun select(color: Int) {
        val previous = hue
        rgb = color and 0xffffff
        java.awt.Color.RGBtoHSB(rgb shr 16, rgb shr 8 and 255, rgb and 255, hsv)
        if (saturation == 0f) hsv[0] = previous
        valid = true
    }

    fun enter(text: String) {
        val digits = text.trim().removePrefix("#")
        val parsed = if (digits.length == 3 || digits.length == 6) Color.parse("#$digits") else null
        if (parsed == null) valid = false else select(parsed.value)
    }

    fun set(h: Float = hue, s: Float = saturation, v: Float = value) {
        if (!h.isFinite() || !s.isFinite() || !v.isFinite()) return
        hsv[0] = h.coerceIn(0f, 1f)
        hsv[1] = s.coerceIn(0f, 1f)
        hsv[2] = v.coerceIn(0f, 1f)
        rgb = java.awt.Color.HSBtoRGB(hue, saturation, value) and 0xffffff
        valid = true
    }

    fun point(area: Box, x: Double, y: Double) {
        if (!area.empty) set(s = ((x - area.x) / area.w).toFloat(), v = 1f - ((y - area.y) / area.h).toFloat())
    }

    fun marker(area: Box): Box {
        val x = area.x + (saturation * area.w).roundToInt()
        val y = area.y + ((1f - value) * area.h).roundToInt()
        return Box(x - 6, y - 6, 12, 12)
    }
}

internal class ColorPicker(
    private val anchor: Box, private val title: String, initial: Int, private val font: Font,
    private val apply: (Int) -> Unit,
) {
    private val openedAt = System.nanoTime()
    private val color = PaletteColor(initial)
    private var input: LineInput? = null
    val description get() = "$title  ${input?.value ?: color.hex}"

    private fun edit() = input ?: LineInput(font, color.hex, 64, true).also { input = it }

    fun close() {
        input?.focus(false)
        input = null
    }

    private fun confirm(dismiss: () -> Unit) {
        if (!color.valid) return
        dismiss()
        apply(color.rgb)
    }

    fun key(event: KeyEvent, close: () -> Unit) {
        when (event.key()) {
            KEY_ESCAPE -> close.invoke()
            KEY_RETURN, KEY_NUMPADENTER -> if (!event.repeat()) confirm(close)
            KEY_TAB -> if (!event.repeat()) {
                if (input == null) edit() else if (color.valid) this.close()
            }
            else -> {
                if (event.hasControlDown()) edit()
                input?.let {
                    val previous = it.value
                    it.key(event)
                    if (it.value != previous) color.enter(it.value)
                }
            }
        }
    }

    fun type(event: CharacterEvent) {
        val field = edit()
        field.type(event)
        color.enter(field.value)
    }

    fun preedit(event: PreeditEvent?) = input?.preedit(event) ?: false

    private fun choose(rgb: Int) {
        close()
        color.select(rgb)
    }

    private fun EditorCanvas.plane(box: Box) {
        val area = box.inset(1)
        hit("palette.sv", box, title) {
            close()
            val drag = Drag(mx, my) { x, y, _ -> color.point(area, x, y) }
            state.drag = drag
            drag.move(mx, my, false)
        }
        val canvas = combine ?: return
        outline(box, theme.ink)
        val offset = Offset(area.x.toFloat(), area.y.toFloat())
        val size = Size(area.w.toFloat(), area.h.toFloat())
        canvas.fillGradientRect(offset, size, leftTopColor = Colors.WHITE, rightTopColor = tone(1f))
        canvas.fillGradientRect(offset, size, Colors.TRANSPARENT, Colors.BLACK, Colors.TRANSPARENT, Colors.BLACK)
        drawable(BlackstoneTheme.drawables.colorPickerHandleChoice, color.marker(area))
    }

    private fun tone(saturation: Float) = Color(java.awt.Color.HSBtoRGB(color.hue, saturation, 1f))

    private fun EditorCanvas.track(index: Int, box: Box) {
        val canvas = combine ?: return
        val count = if (index == 0) 6 else 1
        for (i in 0 until count) {
            val part = box.cell(i, count, 0)
            val left = when (index) {
                0 -> Color(OPAQUE or spectrum[i])
                1 -> Colors.WHITE
                else -> Colors.BLACK
            }
            val right = when (index) {
                0 -> Color(OPAQUE or spectrum[i + 1])
                1 -> tone(1f)
                else -> tone(color.saturation)
            }
            canvas.fillGradientRect(Offset(part.x.toFloat(), part.y.toFloat()), Size(part.w.toFloat(), part.h.toFloat()),
                leftTopColor = left, rightTopColor = right)
        }
    }

    private fun EditorCanvas.channel(layout: ColorPickerLayout, index: Int, id: String, fraction: Float) {
        val max = if (index == 0) 360 else 100
        val label = tr(id)
        val line = layout.channel(index)
        val value = (fraction * max).roundToInt().toString() + if (index == 0) "°" else "%"
        val width = minOf(line.w / 2, widthOf(value) + 4)
        caption(label, line.trim(width), fit = true)
        caption(value, line.right(width), theme.muted, Align.RIGHT, fit = true)
        slider(id, layout.slider(index), label, fraction.toDouble() * max, 0.0, max.toDouble(), 1.0,
            trackOverlay = { track(index, it) }) { next ->
            close()
            val f = next.toFloat() / max
            when (index) {
                0 -> color.set(h = f)
                1 -> color.set(s = f)
                else -> color.set(v = f)
            }
        }
    }

    private fun EditorCanvas.sample(id: String, box: Box, rgb: Int, hint: String, selected: Boolean = false) {
        val hot = hit(id, box, hint) { choose(rgb) }
        fill(box, rgb or OPAQUE)
        if (hot || selected) {
            outline(box, theme.ink)
            outline(box.inset(1), theme.focus)
        }
    }

    fun paint(c: EditorCanvas, close: () -> Unit) = with(c) {
        val layout = ColorPickerLayout(view, anchor)
        hit("palette.dismiss", view.screen, "", focusable = false, click = close)
        block(layout.frame)
        reveal(layout.frame, anchor, openedAt) { contents(c, layout, close) }
    }

    private fun contents(c: EditorCanvas, layout: ColorPickerLayout, close: () -> Unit) = with(c) {
        skin(layout.frame, Surface.PANEL)
        plane(layout.plane)
        channel(layout, 0, "palette.hue", color.hue)
        channel(layout, 1, "palette.saturation", color.saturation)
        channel(layout, 2, "palette.value", color.value)
        val line = input
        if (line != null) field(line, layout.hex, !color.valid)
        else button("palette.hex", layout.hex, color.hex, tr("palette.hex"), style = ButtonStyle.FIELD) { edit() }
        val original = tr("palette.original")
        val current = tr("palette.current")
        sample("palette.original", layout.original, color.original, original)
        fill(layout.current, color.rgb or OPAQUE)
        compact(original, layout.originalLabel, theme.muted)
        compact(current, layout.currentLabel, theme.muted)
        for ((i, rgb) in paletteColors.withIndex()) {
            sample("palette.chip$i", layout.chip(i), rgb, paletteLabels[i], color.rgb == rgb)
        }
        button("palette.reset", layout.reset, tr("reset")) { choose(0xffffff) }
        button("palette.cancel", layout.cancel, tr("cancel"), click = close)
        button("palette.apply", layout.apply, tr("palette.apply"), enabled = color.valid, tone = ButtonTone.POSITIVE) {
            confirm(close)
        }
    }
}
