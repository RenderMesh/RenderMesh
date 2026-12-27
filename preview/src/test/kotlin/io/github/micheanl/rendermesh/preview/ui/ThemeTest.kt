package io.github.micheanl.rendermesh.preview.ui

internal fun panelSurfaceChecks() {
    val red = setOf(Glyph.CLEAR, Glyph.DELETE, Glyph.STOP)
    val green = setOf(Glyph.DONE, Glyph.CONFIRM, Glyph.PLAY)
    check(Glyph.entries.filter { it.buttonTone() == ButtonTone.DANGER }.toSet() == red)
    check(Glyph.entries.filter { it.buttonTone() == ButtonTone.POSITIVE }.toSet() == green)
    check(Glyph.CLEAR.buttonTone(embedded = true) == ButtonTone.NORMAL)
    for (tone in ButtonTone.entries) {
        check(tone.ink(false) == theme.disabled && tone.menuIcon(theme.disabled) == theme.disabled)
        check(tone.ink(true) == if (tone == ButtonTone.NORMAL) theme.ink else theme.text)
        check(tone.ink(true, light = true) == theme.text)
        for (ink in listOf(theme.ink, theme.text)) check((tone.menuIcon(ink) == ink) == (tone == ButtonTone.NORMAL))
    }
    for (surface in listOf(theme.field, theme.axisCap,
        theme.selected, theme.hover)) check(surface ushr 24 in 1..254)
    check(theme.overlay ushr 24 in 1..254)
    check(theme.field != theme.axisCap)
    val layers = mutableListOf<Pair<Box, Any>>()
    val canvas = object : SurfaceCanvas {
        override fun fill(box: Box, color: Int) { layers.add(box to color) }
        override fun skin(box: Box, surface: Surface) { layers.add(box to surface) }
    }
    fun expect(vararg expected: Pair<Box, Any>) {
        check(layers == expected.toList()) { layers }
        layers.clear()
    }

    val layout = EditorLayout(Viewport(640, 400, 1600, 4))
    layout.show(Page.INSPECTOR)
    layout.fitProperties(234, ScrollState())
    val dock = layout.inspector
    check(layout.content == dock.bounds && layout.propertyBounds == dock.inner)
    canvas.panelSurface(dock.body)
    expect(dock.body to Surface.PANEL)

    val column = Column(layout.propertyBounds)
    column.row(24)
    val asset = Column.field(column.row(), 37)
    check(asset.x > dock.body.x && asset.y - layout.propertyBounds.y == 26 && asset.right == layout.propertyBounds.right - Column.INSET)
    canvas.fieldSurface(asset)
    expect(asset to Surface.FIELD)
    canvas.rowSurface(asset, selected = true, hovered = true)
    expect(asset to theme.selected, asset to theme.hover)

    column.space(6)
    val closed = column.next(23)
    val open = column.next(23)
    check(closed == layout.propertyBounds.row(56, 23) && open == layout.propertyBounds.row(81, 23))
    canvas.sectionSurface(closed, expanded = false, hovered = false)
    canvas.sectionSurface(open, expanded = true, hovered = true)
    expect(closed to Surface.COLLAPSED, open to Surface.TITLE, open to theme.hover)

    column.space(4)
    val values = Column.field(column.row(), 56)
    for (axis in 0..2) {
        val field = values.cell(axis, 3, Column.FIELD_GAP)
        check(field.intersect(values) == field && field.w >= 70 && field.h == 22)
        canvas.fieldSurface(field, axis = true)
        expect(field to Surface.FIELD, field.inset(2).left(17) to theme.axisCap)
        canvas.fieldSurface(field, focused = true)
        expect(field to Surface.ACTIVE)
        canvas.fieldSurface(field, numeric = true)
        expect(field to Surface.VALUE)
        canvas.fieldSurface(field, hovered = true, numeric = true)
        expect(field to Surface.HOVER)
        canvas.fieldSurface(field, hovered = true, focused = true)
        expect(field to Surface.ACTIVE)
    }
    for (w in 0..410) for (h in listOf(0, 1, 22)) {
        val box = Box(100, 100, w, h)
        canvas.panelSurface(box)
        canvas.sectionSurface(box, true, true)
        canvas.rowSurface(box, true, true)
        canvas.fieldSurface(box, hovered = true, axis = true)
        check(layers.all { (rect, _) -> !rect.empty && rect.intersect(box) == rect })
        layers.clear()
    }
}
