package io.github.micheanl.rendermesh.preview.ui

import io.github.micheanl.rendermesh.preview.library.AssetBrowserLayout
import io.github.micheanl.rendermesh.preview.ui.combine.ToolAction

internal fun gameView(w: Int, h: Int, gui: Int) =
    Viewport(Math.ceilDiv(w, gui), Math.ceilDiv(h, gui), h, gui, w)

internal fun gameViews(width: Int, height: Int) = sequence {
    for (gui in 1..8) for (dx in 0..3) for (dy in 0..1) {
        yield(gameView(width + dx, height + dy, gui))
    }
}

private fun followGameScale() {
    val chord = checkNotNull(KeyChord.parse("Ctrl+Shift+S"))
    val layout = EditorLayout(gameView(1920, 1080, 1))
    layout.show(Page.INSPECTOR)
    var previous = 0
    for (gui in 1..4) {
        val view = gameView(1920, 1080, gui)
        layout.resize(view)
        check(view.scale == .625f && view.density == .625 * gui)
        check(view.guiUnit == gui && view.pixel(32) == 20 * gui)
        val body = layout.inspector.inner.row(0, layout.inspector.control)
        for ((caption, advance) in listOf("模型颜色" to 36, "Height" to 34, "模型 A" to 28)) {
            val label = LabelLayout(view, body, advance, view.textPixels(theme.size), true, true)
            check(label.unit == gui && label.height == 9 * gui && label.overflow == 0) { "$caption at GUI $gui" }
        }
        check(view.pixel(layout.inspector.control) > previous)
        previous = view.pixel(layout.inspector.control)
        check(layout.content == layout.inspector.bounds && layout.page == Page.INSPECTOR)
        val icon = layout.inspector.tab(0)
        check(view.spriteBox(icon, 14).w == 14 * gui)
        val row = layout.inspector.inner.row(0, layout.inspector.control)
        check(chord.place(view, row) { _, cap -> check(cap.h == Keycap.HEIGHT * gui) })
        val center = view.logical(icon.cx * view.scale.toDouble())
        check(kotlin.math.abs(center - icon.cx) < .00001)
    }
    for (gui in 1..12) {
        val view = gameView(321, 241, gui)
        check(view.width >= 768 && view.height >= 432)
        layout.resize(view)
        check(layout.content.intersect(view.screen) == layout.content)
        check(!layout.inspector.body.empty && !layout.cameraArea.empty)
    }
}

internal fun scaleChecks() {
    followGameScale()
    val resolutions = listOf(320 to 240, 854 to 480, 1280 to 720, 1366 to 768, 1920 to 1080,
        1920 to 1200, 2560 to 1600, 3440 to 1440, 3840 to 2160)
    val commands = listOf("Ctrl+Shift+S", "F2", "Ctrl+Alt+Shift+keypad.enter", "Tab", "Enter", "Ctrl++")
    val actions = List(31) { i -> Popup.Entry("Action $i", commands[i % commands.size], icon = Glyph.MODEL) {} }
    val labels = listOf("操作回放" to 36, "从备份恢复" to 45, "Save as" to 39, "Action 22" to 52, "资源 ".repeat(120) to 2640)
    var scenarios = 0
    for ((w, h) in resolutions) for (view in gameViews(w, h)) {
        val layout = EditorLayout(view)
        layout.show(Page.TREE)
        layout.measureObjects(10000, true)
        val drawer = AssetBrowserLayout(view.screen, false, true, 64, view.span(14))
        check(drawer.panel.intersect(layout.tree).empty && drawer.panel.intersect(layout.selection).empty)
        val assetTools = listOf(drawer.back, drawer.home, drawer.refresh, drawer.toggle, drawer.filter, drawer.sort, drawer.options)
        for (box in assetTools) {
            val pixels = view.pixels(box)
            check(box.w == box.h && kotlin.math.abs(pixels.w - pixels.h) <= 1)
            check(pixels.intersect(view.spriteBox(box.inset(2), 16)) == view.spriteBox(box.inset(2), 16))
        }
        val full = layout.cameraArea
        layout.drawer = drawer.panel
        check(!layout.cameraArea.empty && layout.cameraArea.intersect(drawer.panel).empty)
        check(layout.cameraArea.intersect(layout.content).empty)
        layout.drawer = null
        check(layout.cameraArea == full)
        check(layout.treeBody.panelInset() == layout.list)
        check(layout.filterBar.intersect(layout.treeBody).empty)
        check(layout.selectionBar.intersect(layout.selectionBody).empty)
        val buttons = listOf(layout.selectionModel, layout.selectionFocus, layout.selectionGround, layout.selectionReset)
        val icons = listOf(Glyph.FOLDER, Glyph.FOCUS, Glyph.GROUND, Glyph.RESET, Glyph.MORE, Glyph.VISIBILITY)
        for ((box, glyph) in (buttons + layout.options + layout.fieldLabel(3)).zip(icons)) {
            val pixels = view.pixels(box)
            check(box.w == box.h && kotlin.math.abs(pixels.w - pixels.h) <= 1)
            val icon = view.spriteBox(box.inset(2), glyph.size)
            check(icon.w > 0 && icon.w == icon.h && pixels.intersect(icon) == icon)
        }
        check(buttons.zipWithNext().all { (a, b) -> view.pixel(a.right) < view.pixel(b.x) })
        check(view.pixels(layout.options).x == view.pixels(layout.selectionReset).x)
        for ((row, first) in listOf(0, 6, 3).withIndex()) {
            val label = view.pixels(layout.fieldLabel(row))
            val icon = view.spriteBox(layout.fieldLabel(row), 14)
            check(icon.w > 0 && icon.w == icon.h && label.intersect(icon) == icon)
            check(icon.right < view.pixels(layout.field(first)).x)
        }
        for (n in 0..9) check(layout.selectionBody.panelInset().intersect(layout.field(n)) == layout.field(n))
        val rail = layout.strip
        check(rail.targets.size == ToolAction.entries.size)
        check(rail.targets.zipWithNext().all { (upper, lower) -> upper.bottom < lower.y })
        for (action in ToolAction.entries) {
            val button = rail.targets[action.ordinal]
            check(view.screen.intersect(button) == button && button.right < layout.tree.x)
            val x = button.cx.toDouble()
            val y = button.cy.toDouble()
            check(rail.actionAt(x, y, true) == action)
            if (action.tab != null) check(rail.actionAt(x, y, false) == action)
        }
        val anchor = layout.barButton(ToolAction.PROJECT.ordinal)
        val popup = Popup("项目", anchor, actions, beside = true).layout(view)
        check(popup.list == popup.listBackground.panelInset())
        for (i in 0 until popup.page) {
            val entry = actions[i]
            val line = popup.row(i)
            val inner = line.inset(7, 1)
            val icon = inner.left(maxOf(22, view.span(16)))
            val sprite = view.spriteBox(icon, 16)
            val keys = checkNotNull(entry.keys)
            val keyArea = inner.right(keys.widthIn(view) + 6)
            val title = inner.after(icon.w + 6).trim(keyArea.w)
            check(!title.empty && title.intersect(icon).empty && keyArea.intersect(title).empty)
            check(sprite.w >= 16 && view.pixels(icon).intersect(sprite) == sprite)
            check(keys.place(view, keyArea) { _, rect ->
                check(view.pixels(keyArea).intersect(rect) == rect && sprite.intersect(rect).empty)
            })
        }
        for (box in listOf(popup.row(0).inset(7, 1), popup.row(popup.page - 1).inset(7, 1),
            layout.scope.inset(7, 5), layout.field(1).inset(4), drawer.search, drawer.label(drawer.cell(0), true))) {
            for ((text, size) in labels) for (fit in listOf(false, true)) for (shadow in listOf(false, true)) {
                val label = LabelLayout(view, box, size, view.textPixels(theme.size), fit, shadow)
                val area = view.pixels(box)
                check(!area.empty && label.capacity > 0) { "$text at $w x $h, density=${view.density}, $area" }
                check(label.top >= area.y && label.top + label.height <= area.bottom)
                check(label.width in 1..area.w && label.overflow >= 0)
                if (label.height >= 9) check(label.scale == label.unit.toFloat())
            }
        }
        scenarios++
    }
    check(scenarios == 576)
}
