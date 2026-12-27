package io.github.micheanl.rendermesh.preview.ui

import kotlin.math.round
import kotlin.math.roundToInt
import top.fifthlight.combine.theme.Theme.Drawables
import top.fifthlight.combine.theme.blackstone.BlackstoneTheme
import top.fifthlight.combine.ui.style.DrawableSet
import top.fifthlight.combine.ui.style.get
import top.fifthlight.combine.widget.WidgetState
import top.fifthlight.combine.widget.getByState

internal enum class ButtonTone {
    NORMAL, POSITIVE, DANGER;

    fun ink(enabled: Boolean, light: Boolean = false) = when {
        !enabled -> theme.disabled
        this != NORMAL || light -> theme.text
        else -> theme.ink
    }

    fun menuIcon(ink: Int) = when {
        ink == theme.disabled || this == NORMAL -> ink
        this == DANGER -> if (ink == theme.ink) 0xff841414.toInt() else theme.error
        else -> if (ink == theme.ink) 0xff145221.toInt() else 0xff92e899.toInt()
    }
}

internal class ButtonFaces(private val skin: Drawables) {
    private val positive = with(skin.button) {
        copy(
            normal = normal.tinted(0xff409f49.toInt()),
            focus = focus.tinted(0xff48ad53.toInt()),
            hover = hover.tinted(0xff48ad53.toInt()),
        )
    }

    fun face(tone: ButtonTone, selected: Boolean, icon: Boolean, listItem: Boolean = false): DrawableSet = when {
        tone == ButtonTone.DANGER -> skin.warningButton
        tone == ButtonTone.POSITIVE -> positive
        listItem -> skin.selectItem[selected]
        selected -> skin.selectedIconButton
        icon -> skin.iconButton
        else -> skin.button
    }
}

private val buttons by lazy { ButtonFaces(BlackstoneTheme.drawables) }

private fun EditorCanvas.widgetState(id: String, over: Boolean) = when {
    over && state.pressed == id -> WidgetState.ACTIVE
    over || interactive && state.focus == id -> WidgetState.HOVER
    else -> WidgetState.NORMAL
}

internal fun EditorCanvas.buttonFace(
    id: String, box: Box, over: Boolean, enabled: Boolean, selected: Boolean, listItem: Boolean = false,
    tone: ButtonTone = ButtonTone.NORMAL, icon: Boolean = false,
): Int {
    val style = widgetState(id, over)
    if (listItem && !selected && style == WidgetState.NORMAL) return if (enabled) theme.text else theme.disabled
    val background = buttons.face(tone, selected, icon, listItem)
    drawable(background.getByState(style, enabled), box)
    if (enabled && style != WidgetState.ACTIVE) hoverGlow(id, box)
    return tone.ink(enabled, light = style == WidgetState.ACTIVE || listItem && !selected)
}

internal fun EditorCanvas.checkFace(box: Box, checked: Boolean, enabled: Boolean, over: Boolean) {
    if (g == null || !visible(box)) return
    val style = when {
        over && state.pressed != null -> WidgetState.ACTIVE
        over -> WidgetState.HOVER
        else -> WidgetState.NORMAL
    }
    drawable(BlackstoneTheme.drawables.checkbox[checked].getByState(style, enabled), box.centeredSquare(box.h))
}

internal fun EditorCanvas.dropdown(
    id: String, box: Box, value: String, label: String, enabled: Boolean = true, icon: Glyph? = null, click: () -> Unit,
) {
    val over = hit(id, box, label, enabled, click = click)
    if (g == null || !visible(box)) return
    val skin = BlackstoneTheme.drawables
    val expanded = state.popupAnchor == box
    val style = widgetState(id, over || expanded)
    drawable(skin.selectMenuBox.getByState(style, enabled), box)
    val content = box.inset(7, 5)
    val indicator = if (expanded) skin.selectIconUp else skin.selectIconDown
    val arrow = content.right(minOf(content.w, 16)).centeredSquare(12)
    drawable(indicator, arrow)
    val ink = when {
        !enabled -> theme.muted
        style == WidgetState.ACTIVE -> theme.text
        else -> theme.ink
    }
    val offset = if (icon == null) 0 else 24
    if (icon != null) glyph(icon, content.left(20), ink)
    caption(value.ifBlank { label }, content.after(offset).trim(arrow.w + 8), ink, fit = true)
}

internal class SliderLayout(box: Box) {
    private val height = minOf(box.h, 24)
    private val width = minOf((height * 10 / 16).coerceAtLeast(1), box.w - 1)
    val track = Box(box.x + width / 2, box.cy - height / 2, box.w - width, height)
    fun fraction(x: Double) = ((x - track.x) / track.w).coerceIn(0.0, 1.0)
    fun handle(fraction: Double): Box {
        val offset = (track.w * fraction.coerceIn(0.0, 1.0)).roundToInt()
        return Box(track.x + offset - width / 2, track.y, width, height)
    }
}

internal fun EditorCanvas.slider(
    id: String, box: Box, label: String, value: Double, minimum: Double, maximum: Double,
    increment: Double, enabled: Boolean = true, trackOverlay: ((Box) -> Unit)? = null, change: (Double) -> Unit,
) {
    if (box.empty || box.w <= 8 || minimum >= maximum || increment <= 0) return
    val layout = SliderLayout(box)
    val span = maximum - minimum
    if (!value.isFinite() || !span.isFinite() || !increment.isFinite()) return
    fun set(v: Double, step: Double = increment) {
        val snapped = when {
            v <= minimum -> minimum
            v >= maximum -> maximum
            else -> minimum + round((v - minimum) / step) * step
        }
        change(snapped.coerceIn(minimum, maximum))
    }
    val hot = hit(id, box, label, enabled, keyboardAction = { set(value + increment) }) {
        val drag = Drag(mx, my) { x, _, fine ->
            set(minimum + layout.fraction(x) * span, if (fine) increment * .1 else increment)
        }
        state.drag = drag
        drag.move(mx, my, state.shift)
    }
    if (keyboard && enabled && interactive) state.adjust(id) { set(value + increment * it) }
    if (g == null || !visible(box)) return
    val skin = BlackstoneTheme.drawables
    val style = widgetState(id, hot || state.pressed == id)
    val handle = layout.handle((value - minimum) / span)
    drawable(skin.sliderActiveTrack.getByState(style, enabled), layout.track)
    if (trackOverlay == null) {
        drawable(skin.sliderInactiveTrack.getByState(style, enabled), layout.track.after(handle.cx - layout.track.x))
        drawable(skin.sliderHandle.getByState(style, enabled), handle)
    } else {
        val inner = layout.track.inset(2, 6)
        if (!inner.empty) trackOverlay(inner)
        drawable(skin.colorPickerSliderHandleHollow.getByState(style, enabled), handle)
    }
}

internal enum class ButtonStyle { PLAIN, FIELD, ASSET }

internal fun EditorCanvas.button(
    id: String, box: Box, label: String, hint: String = label,
    selected: Boolean = false, enabled: Boolean = true, flat: Boolean = false,
    tint: Int = theme.text, align: Align = Align.CENTER, style: ButtonStyle = ButtonStyle.PLAIN,
    tone: ButtonTone = ButtonTone.NORMAL,
    click: () -> Unit,
) {
    val over = hit(id, box, hint, enabled, click = click)
    if (g == null || !visible(box)) return
    val pressed = over && state.pressed == id
    val ink = if (style == ButtonStyle.FIELD) {
        fieldSurface(box, over, pressed)
        if (enabled) tint else theme.disabled
    } else {
        val foreground = buttonFace(id, box, over, enabled, selected, tone = tone)
        if (enabled && tint != theme.text && foreground != theme.ink) tint else foreground
    }
    val inset = if (flat || box.w < 28) 3 else 5
    val content = box.inset(inset, 4)
    if (content.empty) return
    val text = label.ifBlank { hint }.ifBlank { "…" }
    val face = if (pressed) content.row(1, content.h - 1) else content
    if (style == ButtonStyle.ASSET) {
        caption(text, face, ink, align)
    } else {
        compact(text, face, ink, align, theme.size)
    }
}

internal fun EditorCanvas.check(
    id: String, box: Box, label: String, checked: Boolean, enabled: Boolean = true, click: () -> Unit,
) {
    val over = hit(id, box, label, enabled, click = click)
    if (g == null || !visible(box)) return
    rowSurface(box, false, over)
    val face = box.right(minOf(22, box.w)).centeredSquare(18)
    checkFace(face, checked, enabled, over)
    caption(label, box.trim(face.w + 10).after(1), if (enabled) theme.text else theme.disabled, fit = true)
}

internal fun EditorCanvas.menuItem(
    id: String, box: Box, label: String, shortcut: String = "", enabled: Boolean = true,
    selected: Boolean = false, checked: Boolean? = null, icon: Glyph? = null, keys: KeyChord? = null, click: () -> Unit,
) {
    val status = checked?.let { if (it) tr("ui.on") else tr("ui.off") }
    val detail = shortcut
    val hint = if (status != null) "$label  $status" else if (detail.isEmpty()) label else "$label  $detail"
    val over = hit(id, box, hint, enabled, click = click)
    if (g == null || !visible(box)) return
    val ink = buttonFace(id, box, over, enabled, selected, listItem = true)
    val cap = keys?.widthIn(view) ?: 0
    val right = when {
        detail.isEmpty() -> 0
        cap in 1..(box.w - PopupLayout.LABEL_SPACE) -> cap + 6
        else -> minOf(box.w / 2, widthOf(detail, 1.25f) + 12)
    }
    val inner = box.inset(7, 1)
    val row = if (checked == null) inner else {
        checkFace(inner.right(18).centeredSquare(18), checked, enabled, over)
        inner.trim(22)
    }
    val content = if (icon == null) row else {
        val slot = maxOf(22, view.span(icon.size)).coerceAtMost(row.w / 3)
        glyph(icon, row.left(slot), icon.buttonTone(embedded = true).menuIcon(ink))
        row.after(slot + 6)
    }
    caption(label, content.trim(right), ink, fit = true)
    if (right > 0) {
        val color = if (!selected && !over && checked != true) theme.muted else ink
        val area = content.right(right)
        if (keys == null || !keycaps(keys, area)) compact(detail, area, color, Align.RIGHT, 1.25f)
    }
}

internal fun EditorCanvas.numeric(
    id: String, box: Box, label: String, value: Double, display: String, step: Double,
    input: LineInput?, invalid: Boolean, tint: Int = theme.muted,
    edit: () -> Unit, change: (Double) -> Unit,
) {
    if (input != null) {
        field(input, box, invalid)
        return
    }
    val over = hit(id, box, "$label  $display", keyboardAction = edit) {
        var previous = mx
        var current = value
        state.drag = Drag(mx, my, edit) { x, _, fine ->
            current += (x - previous) * step * if (fine) 0.1 else 1.0
            previous = x
            if (current.isFinite()) change(current)
        }
    }
    val axis = box.w >= AXIS_WIDTH + 12 && label.length == 1 && label[0] in "XYZ"
    fieldSurface(box, over, state.pressed == id, axis, numeric = true)
    if (axis) caption(label, box.left(AXIS_WIDTH).inset(2, 4), tint, Align.CENTER, 1.45f, fit = true)
    val body = if (axis) box.after(AXIS_WIDTH).trim(4).inset(0, 4) else box.inset(4)
    val scale = minOf(theme.size, box.h / 11f, if (body.w < 64) 1.45f else theme.size)
    caption(display, body, align = Align.CENTER, size = scale)
}

internal fun EditorCanvas.swatch(id: String, box: Box, label: String, rgb: Int, click: () -> Unit) {
    val over = hit(id, box, label, click = click)
    if (combine == null || !visible(box)) return
    val skin = BlackstoneTheme.drawables
    val open = state.popupAnchor == box
    drawable(skin.selectMenuBox.getByState(widgetState(id, over || open)), box)
    val inside = box.inset(7, 6)
    val sample = inside.trim(20)
    fill(sample, rgb or 0xff000000.toInt())
    drawable(if (open) skin.selectIconUp else skin.selectIconDown, inside.right(14).centeredSquare(12))
}

internal fun EditorCanvas.radio(id: String, box: Box, label: String, chosen: Boolean, click: () -> Unit) {
    val over = hit(id, box, label, click = click)
    if (combine == null || !visible(box)) return
    val state = widgetState(id, over)
    val skin = BlackstoneTheme.drawables
    drawable(skin.button.getByState(state), box)
    val content = box.inset(6, 4)
    drawable(skin.radio[chosen].getByState(state), content.left(18).centeredSquare(16))
    compact(label, content.after(22), if (state == WidgetState.ACTIVE) theme.text else theme.ink)
}
