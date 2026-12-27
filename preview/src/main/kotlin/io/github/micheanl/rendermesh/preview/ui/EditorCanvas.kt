package io.github.micheanl.rendermesh.preview.ui

import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.Style
import top.fifthlight.combine.core.paint.Canvas
import top.fifthlight.combine.theme.blackstone.BlackstoneTextures
import top.fifthlight.combine.theme.blackstone.BlackstoneTheme

internal enum class Align { LEFT, CENTER, RIGHT }

internal class EditorCanvas(
    val g: GuiGraphicsExtractor?, val font: Font, val view: Viewport, val mx: Double, val my: Double,
    val state: Interaction, val keyboard: Boolean = false, private val selection: TextSelection? = null,
    val combine: Canvas? = null,
) : SurfaceCanvas {
    val width get() = view.width
    val height get() = view.height
    private var clip = view.screen
    var interactive = true
    var consumed = false
        private set
    var action: (() -> Unit)? = null
        private set
    private var focused: Box? = null
    private var hovered: String? = null
    private var hint = ""
    private var hintKey = ""
    private var hintBox: Box? = null
    private var rolling = false

    fun block(box: Box) {
        if (interactive && contains(box)) {
            action = null
            consumed = true
            hovered = null
            hint = ""
        }
    }

    fun contains(box: Box) = clip.contains(mx, my) && box.contains(mx, my)

    fun hit(
        id: String, box: Box, description: String, enabled: Boolean = true,
        keyboardAction: (() -> Unit)? = null, focusable: Boolean = true,
        tip: Boolean = false, shortcut: String = "", click: () -> Unit,
    ): Boolean {
        if (!interactive || !visible(box)) return false
        if (enabled && focusable) {
            if (keyboard) state.register(id, description, keyboardAction ?: click)
            if (state.focus == id) focused = box.intersect(clip)
        }
        if (!contains(box)) return false
        hovered = id
        hint = if (tip) description else ""
        hintKey = shortcut
        hintBox = box
        action = if (enabled) click else null
        consumed = true
        return enabled
    }

    fun press() { state.pressed = hovered }

    fun finish(silent: Boolean = false) {
        if (g == null) return
        focused?.let { outline(it, theme.focusLine) }
        state.pointer(hovered)
        if (!rolling) state.stopRolling()
        if (silent || hint.isBlank() || !state.showTip) return
        val anchor = hintBox ?: return
        val chord = KeyChord.parse(hintKey)
        val caps = chord?.widthIn(view) ?: if (hintKey.isEmpty()) 0 else widthOf(hintKey)
        val extra = if (caps == 0) 0 else caps + 8
        val w = (18 + widthOf(hint) + extra).coerceAtMost(maxOf(width / 2, extra + 80).coerceAtMost(width - 12))
        val x = if (anchor.right + w + 6 < width) anchor.right + 6 else maxOf(4, anchor.x - w - 6)
        val box = Box(x, (anchor.cy - 14).coerceIn(4, height - 32), w, 28)
        fill(box, theme.overlay)
        val inner = box.inset(9, 0)
        caption(hint, inner.trim(extra))
        if (caps > 0 && (chord == null || !keycaps(chord, inner.right(caps)))) compact(hintKey, inner.right(caps))
    }

    fun clipped(box: Box, draw: () -> Unit) {
        val previous = clip
        val next = box.intersect(previous)
        if (next.empty) return
        if (g != null) {
            val pose = g.pose()
            val bounds = next.scissor(pose.m00(), pose.m11(), pose.m20(), pose.m21())
            pose.pushMatrix()
            try {
                pose.identity()
                g.enableScissor(bounds.x, bounds.y, bounds.right, bounds.bottom)
            } finally {
                pose.popMatrix()
            }
        }
        clip = next
        try {
            draw()
        } finally {
            clip = previous
            g?.disableScissor()
        }
    }

    override fun skin(box: Box, surface: Surface) {
        if (combine == null || !visible(box)) return
        drawable(when (surface) {
            Surface.PANEL -> BlackstoneTextures.widget_background_background_dark
            Surface.TITLE -> BlackstoneTextures.widget_background_background_gray_title
            Surface.COLLAPSED -> BlackstoneTextures.widget_background_background_dark_title
            Surface.FIELD -> BlackstoneTheme.drawables.editText.normal
            Surface.VALUE -> BlackstoneTheme.drawables.editText.disabled
            Surface.HOVER -> BlackstoneTheme.drawables.editText.hover
            Surface.ACTIVE -> BlackstoneTheme.drawables.editText.active
        }, box)
    }

    override fun fill(box: Box, color: Int) = rect(box.x, box.y, box.w, box.h, color)

    fun rect(x: Int, y: Int, w: Int, h: Int, color: Int) {
        if (w > 0 && h > 0) g?.fill(x, y, x + w, y + h, color)
    }

    fun visible(box: Box) = !box.empty && box.x < clip.right && box.right > clip.x && box.y < clip.bottom && box.bottom > clip.y

    fun outline(box: Box, color: Int, stroke: Int = 1) {
        rect(box.x, box.y, box.w, stroke, color)
        rect(box.x, box.bottom - stroke, box.w, stroke, color)
        rect(box.x, box.y + stroke, stroke, box.h - 2 * stroke, color)
        rect(box.right - stroke, box.y + stroke, stroke, box.h - 2 * stroke, color)
    }

    fun line(ax: Double, ay: Double, bx: Double, by: Double, thick: Float, color: Int) {
        val graphics = g ?: return
        val dx = bx - ax
        val dy = by - ay
        val length = hypot(dx, dy).toFloat()
        if (!length.isFinite() || length < 0.01f) return
        val pose = graphics.pose()
        pose.pushMatrix()
        pose.translate(ax.toFloat(), ay.toFloat()).rotate(atan2(dy, dx).toFloat()).scale(length + 0.75f, thick * 0.5f)
        graphics.fill(0, -1, 1, 1, color)
        pose.popMatrix()
    }

    fun widthOf(label: String, size: Float = theme.size) =
        view.span((font.width(label) + 1) * view.textPixels(size))

    private inline fun textAt(graphics: GuiGraphicsExtractor, x: Int, top: Int, unit: Float, draw: () -> Unit) {
        val pose = graphics.pose()
        pose.pushMatrix()
        try {
            pose.scale((1.0 / view.density).toFloat()).translate(x.toFloat(), top.toFloat()).scale(unit)
            draw()
        } finally {
            pose.popMatrix()
        }
    }

    fun compact(
        label: String, box: Box, color: Int = theme.text, align: Align = Align.CENTER, size: Float = 1.35f,
    ) = caption(label, box, color, align, size, fit = true)

    fun caption(
        label: String, box: Box, color: Int = theme.text, align: Align = Align.LEFT, size: Float = theme.size,
        bold: Boolean = false, fit: Boolean = false,
    ) {
        val graphics = g ?: return
        if (label.isEmpty() || !visible(box)) return
        val value = Component.literal(label)
        if (bold) value.setStyle(Style.EMPTY.withBold(true))
        val measured = font.width(value)
        val layout = LabelLayout(view, box, measured, view.textPixels(size), fit, color != theme.ink)
        val maximum = layout.capacity
        if (maximum <= 0 || layout.bounds.empty) return
        val roll = layout.overflow > 0 && interactive && state.drag == null && contains(box)
        val left = layout.bounds.x
        val x = when {
            roll -> {
                rolling = true
                left - state.labelOffset(label, box, layout.overflow)
            }
            align == Align.LEFT -> left
            align == Align.CENTER -> left + (layout.bounds.w - layout.width) / 2
            else -> layout.bounds.right - layout.width
        }
        fun draw() = textAt(graphics, x, layout.top, layout.scale) {
            if (measured <= maximum || roll) graphics.text(font, value, 0, 0, color, color != theme.ink)
            else {
                val dots = "…"
                val width = font.width(dots)
                if (width <= maximum) {
                    val head = font.substrByWidth(value, maximum - width)
                    graphics.text(font, net.minecraft.locale.Language.getInstance().getVisualOrder(head), 0, 0, color, color != theme.ink)
                    graphics.text(font, dots, maximum - width, 0, color, color != theme.ink)
                }
            }
        }
        if (roll || layout.height + layout.unit * 2 > layout.bounds.h || layout.width + layout.unit > layout.bounds.w)
            clipped(box) { draw() }
        else draw()
    }

    fun previewFrame(box: Box) {
        if (g == null || !visible(box)) return
        fieldSurface(box)
        val pose = g.pose()
        pose.pushMatrix()
        try {
            pose.scale((1.0 / view.density).toFloat())
            view.pixels(box.inset(4)).previewGrid(maxOf(8, view.pixel(10))) { x, y, w, h, color -> rect(x, y, w, h, color) }
        } finally {
            pose.popMatrix()
        }
    }

    fun prompt(line: LineInput?, box: Box, placeholder: String = "", standalone: Boolean = true) {
        block(box)
        if (standalone) panelSurface(box)
        fieldSurface(box, focused = line != null)
        if (line != null) inputText(line, box)
        if (line == null || line.value.isEmpty()) caption(placeholder, box.inset(6, 4), theme.muted)
    }

    fun searchField(
        id: String, box: Box, text: String, input: LineInput?, placeholder: String,
        onClear: () -> Unit, onFocus: () -> Unit, showPlaceholder: Boolean = true,
    ) {
        val value = input?.value ?: text
        val slots = SearchField(box, value.isNotEmpty())
        val over = hit(id, slots.target, placeholder, click = onFocus)
        fieldSurface(box, over, input != null)
        glyph(Glyph.SEARCH, slots.icon.inset(3), theme.muted)
        if (input != null) inputText(input, slots.text)
        if (value.isEmpty() && showPlaceholder) caption(placeholder, slots.text.after(6).inset(0, 4), theme.disabled, fit = true)
        if (input == null && value.isNotEmpty()) caption(value, slots.text.after(6).inset(0, 4), fit = true)
        if (!slots.clear.empty) iconButton("$id.clear", slots.clear.inset(2), Glyph.CLEAR, tr("clear"), flat = true, click = onClear)
    }

    fun field(input: LineInput, box: Box, invalid: Boolean = false) {
        fieldSurface(box, focused = !invalid)
        if (invalid) outline(box, theme.error, 2)
        inputText(input, box)
    }

    private fun inputText(input: LineInput, box: Box) {
        val graphics = g ?: return
        if (!visible(box)) return
        val content = box.inset(4, 3)
        if (content.empty) return
        val pixels = view.pixels(content)
        if (pixels.empty) return
        val unit = minOf(view.fitText(content, 0, view.textPixels(theme.size)).toFloat(), pixels.h / 9f)
        val offset = input.caretOffset
        val advance = (offset * unit).roundToInt()
        val caret = minOf(view.pixel(box.x + 6) + advance, pixels.right - (6 * unit).roundToInt())
        val left = caret - advance
        val top = pixels.y + (pixels.h - (9 * unit).roundToInt()) / 2
        val guiScale = view.scale / view.density
        val nativeX = (caret * guiScale).roundToInt() - offset
        val nativeY = (top * guiScale).roundToInt()
        if (interactive) selection?.bind(input, box.intersect(clip), left / view.density, unit / view.density)
        clipped(content) {
            textAt(graphics, left, top, unit) {
                graphics.pose().translate(-nativeX.toFloat(), -nativeY.toFloat())
                input.draw(graphics, nativeX, nativeY, interactive && contains(box))
            }
        }
    }
}

internal fun Minecraft.canvas(
    view: Viewport, g: GuiGraphicsExtractor, state: Interaction, selection: TextSelection?, combine: Canvas,
) = EditorCanvas(
    g, font, view, view.logical(mouseHandler.getScaledXPos(window)), view.logical(mouseHandler.getScaledYPos(window)),
    state, selection = selection, combine = combine,
)
