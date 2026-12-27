package io.github.micheanl.rendermesh.preview.ui

internal object Theme {
    val scrim = 0x66000000
    val ink = 0xff141518.toInt()
    val axisLabel = 0xffc0c0c0.toInt()
    val axisCap = 0x40ffffff
    val field = 0xb0090909.toInt()
    val hover = 0x38ffffff
    val selected = 0x26000000
    val focusLine = 0xffcecece.toInt()
    val focus = 0xffffffff.toInt()
    val text = 0xffffffff.toInt()
    val muted = 0xffdedede.toInt()
    val disabled = 0xff999999.toInt()
    val disabledIcon = 0xff9d9d9d.toInt()
    val error = 0xffff9d94.toInt()
    val overlay = 0xd0101010.toInt()
    const val size = 1.5f
}

internal val theme get() = Theme

internal const val AXIS_WIDTH = 19

internal enum class Surface { PANEL, TITLE, COLLAPSED, FIELD, VALUE, HOVER, ACTIVE }

internal interface SurfaceCanvas {
    fun fill(box: Box, color: Int)
    fun skin(box: Box, surface: Surface)
}

internal object MenuStyle {
    const val BORDER = 4
    const val TOP = 6
    const val BOTTOM = 11
    const val INSETS = TOP + BOTTOM
    const val ROW = 27
}

internal fun Box.panelInset(): Box {
    if (empty) return this
    val horizontal = minOf(MenuStyle.BORDER, (w - 1) / 2)
    val top = minOf(MenuStyle.TOP, (h - 1) / 2)
    val bottom = minOf(MenuStyle.BOTTOM, h - top - 1)
    return inset(horizontal, 0).row(top, h - top - bottom)
}

internal fun SurfaceCanvas.panelSurface(box: Box) {
    if (!box.empty) skin(box, Surface.PANEL)
}

internal fun SurfaceCanvas.rowSurface(box: Box, selected: Boolean, hovered: Boolean) {
    if (box.empty) return
    if (selected) fill(box, theme.selected)
    if (hovered) fill(box, theme.hover)
}

internal fun SurfaceCanvas.sectionSurface(box: Box, expanded: Boolean, hovered: Boolean) {
    if (box.empty) return
    skin(box, if (expanded) Surface.TITLE else Surface.COLLAPSED)
    if (hovered) fill(box, theme.hover)
}

internal fun SurfaceCanvas.fieldSurface(
    box: Box, hovered: Boolean = false, focused: Boolean = false, axis: Boolean = false, numeric: Boolean = false,
) {
    if (box.empty) return
    skin(box, when {
        focused -> Surface.ACTIVE
        hovered -> Surface.HOVER
        numeric -> Surface.VALUE
        else -> Surface.FIELD
    })
    if (axis && box.w > 4 && box.h > 4) fill(box.inset(2).left(minOf(AXIS_WIDTH - 2, box.w - 4)), theme.axisCap)
}
