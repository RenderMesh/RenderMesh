package io.github.micheanl.rendermesh.preview.ui

import io.github.micheanl.rendermesh.preview.scene.Panel
import kotlin.random.Random

internal fun editorLayoutChecks() {
    inspectorDockChecks()
    historyHeightChecks()
    textControlChecks()
    check(gameView(1920, 1080, 2).textPixels(theme.size) == 2)
    check(gameView(2560, 1600, 4).textPixels(theme.size) == 4)
    val random = Random(820)
    repeat(256) {
        val w = random.nextInt(320, 5000)
        val h = random.nextInt(240, 2700)
        val gui = random.nextInt(1, 6)
        val view = gameView(w, h, gui)
        check(view.density == view.scale.toDouble() * gui)
        for (size in listOf(1.1f, 1.3f, 1.5f, 2f)) {
            val unit = view.textPixels(size)
            check(unit > 0 && (size != theme.size || unit == view.guiUnit))
            val width = 53 * unit
            val origin = view.pixel(17)
            check(view.pixel(17 + view.span(width)) - origin >= width)
            val end = (origin + width) / view.density
            check(kotlin.math.abs((end - origin / view.density) / (unit / view.density) - 53.0) < .00001)
        }
        val state = EditorLayout(view)
        state.measureObjects(1, true)
        val scroll = ScrollState()
        state.show(Page.INSPECTOR)
        repeat(8) {
            val height = random.nextInt(1, view.height * 3)
            state.fitProperties(height, scroll)
            val panel = state.content
            check(panel == state.inspector.bounds && panel.bottom <= view.height - EditorLayout.MARGIN)
            check(scroll.visible == minOf(height, state.inspector.capacity) && scroll.offset <= scroll.limit)
            check(scroll.limit == (height - state.propertyBounds.h).coerceAtLeast(0))
            check(state.at(panel.cx.toDouble(), panel.bottom.toDouble()) == Page.SCENE)
            scroll.move(random.nextInt(0, height + 1))
        }
        state.dismiss()
        check(state.page == Page.SCENE && state.content.empty && !state.clean)
        for (page in Page.entries) {
            state.show(page)
            check(state.tabTogglesTree(null) == (page == Page.SCENE || page == Page.TREE))
            check(!state.tabTogglesTree("toolbar.HIERARCHY"))
            check(state.viewport == view.screen)
            check(state.content.empty == (page == Page.SCENE))
            check(state.feedbackBottom in 132 until state.viewport.bottom)
            if (page == Page.TREE) check(state.content.bottom + EditorLayout.GAP == state.selection.y)
            if (page == Page.SCENE || page == Page.TREE) check(state.selection.intersect(view.screen) == state.selection)
            if (page != Page.SCENE) {
                val box = state.content
                check(view.screen.intersect(box) == box)
                check(state.at(box.cx.toDouble(), box.cy.toDouble()) == page)
                check(state.at(box.right.toDouble(), box.cy.toDouble()) == Page.SCENE)
                check(state.at(view.width / 2.0, view.height / 2.0) == Page.SCENE)
                state.toggleClean()
                check(state.clean && state.page == Page.SCENE && state.content.empty)
                state.toggleClean()
                check(!state.clean && state.page == page && state.content == box)
                state.resize(Viewport(w, h))
                check(state.viewport == Viewport(w, h).screen && state.page == page)
                state.resize(view)
                check(state.content == box)
                check(state.dismiss())
            }
            check(!state.dismiss())
            check(state.page == Page.SCENE && state.content.empty)
        }
        state.open(Page.TREE)
        state.measureObjects(1)
        check(state.listRows == 1 && state.row(0).w == state.list.w)
        check(state.rowAt(state.list.right - 3.0, state.row(0).cy.toDouble()) == 0)
        check(state.at(state.list.cx.toDouble(), state.list.bottom + 3.0) == Page.TREE)
        state.measureObjects(10000)
        check(state.content.bottom + EditorLayout.GAP == state.selection.y)
        check(state.listRows > 1 && state.listRows < 10000)
        check(state.page == Page.TREE && state.listRows >= 1)
        for (row in 0 until state.listRows) {
            val box = state.row(row)
            check(state.rowAt(box.cx.toDouble(), box.cy.toDouble()) == row)
            check(state.list.intersect(box) == box)
            check(box.right == state.list.right && box.x == state.list.x)
            check(state.rowAt(box.right - .01, box.cy.toDouble()) == row)
        }
        check(state.rowAt(state.list.cx.toDouble(), state.list.bottom.toDouble()) == null)
        state.toggleObjects()
        check(state.page == Page.SCENE)
        state.toggleClean()
        check(state.dismiss() && !state.clean)
    }
}

private fun inspectorDockChecks() {
    val dimensions = listOf(320 to 240, 854 to 480, 1280 to 720, 1314 to 1536, 1366 to 768, 1920 to 1080,
        1920 to 1200, 2560 to 1600, 3440 to 1440, 3840 to 2160)
    check(InspectorTab.header == listOf(InspectorTab.DATA))
    for (page in Page.entries) for (panel in Panel.entries) {
        val selected = InspectorTab.entries.filter { it.selected(page, panel) }
        val expected = when (page) {
            Page.INSPECTOR -> panel
            Page.RENDER -> Panel.RENDER
            Page.PHYSICS -> Panel.COLLISION
            else -> null
        }
        check(selected.map { it.panel } == listOfNotNull(expected))
        val visible = InspectorTab.header.filter { it.selected(page, panel) }
        check(visible.map { it.panel } == listOfNotNull(expected?.takeIf { it == Panel.DATA }))
    }
    for ((width, height) in dimensions) for (view in gameViews(width, height)) {
        val layout = EditorLayout(view)
        layout.measureObjects(1, true)
        val dock = layout.inspector
        val navigation = listOf(dock.back) + InspectorTab.header.indices.map(dock::tab)
        val actions = listOf(dock.focus, dock.handles, dock.more, dock.delete)
        val buttons = navigation + actions
        check(dock.bounds.x == layout.strip.right + EditorLayout.MARGIN)
        check(dock.bounds.y == EditorLayout.MARGIN && dock.bounds.right <= view.width / 2)
        check(dock.bounds.intersect(view.screen) == dock.bounds)
        check(navigation.size == 2 && actions.size == 4)
        check(dock.back.x == dock.body.x && dock.delete.right == dock.body.right)
        check(buttons.all { it.intersect(layout.viewport) == it && it.x > layout.strip.right })
        check(navigation.last().right + 12 <= actions.first().x)
        for (row in listOf(navigation, actions)) {
            check(row.zipWithNext().all { (a, b) -> a.right + 3 == b.x })
        }
        for (box in buttons) {
            check(box.y == dock.bounds.y && box.bottom + 4 == dock.body.y)
            check(box.w == box.h && box.intersect(dock.bounds) == box)
            val pixels = view.pixels(box)
            check(kotlin.math.abs(pixels.h - pixels.w) <= 1)
            val icon = view.spriteBox(box.inset(2), 14)
            check(icon.w >= 14 && pixels.intersect(icon) == icon)
        }
        for (page in listOf(Page.INSPECTOR, Page.RENDER, Page.PHYSICS)) {
            layout.show(page)
            check(layout.content == dock.bounds && layout.cameraArea.x == dock.bounds.right)
            for (slot in layout.strip.targets) {
                val x = slot.cx.toDouble()
                val y = slot.cy.toDouble()
                check(layout.onTool(x, y) && layout.blocksGizmo(x, y) && slot.intersect(layout.content).empty)
            }
            for (box in buttons) {
                val x = box.cx.toDouble()
                val y = box.cy.toDouble()
                check(layout.at(x, y) == page && layout.blocksGizmo(x, y) && !layout.onTool(x, y))
            }
            check(layout.at(dock.bounds.right.toDouble(), dock.body.cy.toDouble()) == Page.SCENE)
            dockScrollChecks(layout)
        }
    }
}

private fun dockScrollChecks(layout: EditorLayout) {
    val dock = layout.inspector
    val width = dock.inner.w
    val scroll = ScrollState()
    val cap = dock.capacity
    check(cap > 0)
    for (height in listOf(0, 22, cap - 1, cap, cap + 1, cap * 4, cap + 17, 22)) {
        layout.fitProperties(height, scroll)
        val viewport = dock.inner
        val limit = (height - cap).coerceAtLeast(0)
        check(layout.content == dock.bounds && layout.propertyBounds == viewport)
        check(viewport.w == width && viewport.h == height.coerceIn(1, cap))
        check(scroll.visible == viewport.h && scroll.limit == limit && scroll.offset in 0..limit)
        check(dock.delete.bottom + 4 == dock.body.y && dock.body.bottom == dock.bounds.bottom)
        check(layout.at(dock.body.cx.toDouble(), dock.bounds.bottom.toDouble()) == Page.SCENE)
        scroll.reset()
        scroll.page(1, 24)
        check(scroll.offset == minOf(limit, (cap - 24).coerceAtLeast(1)))
        scroll.move(Int.MAX_VALUE)
        check(viewport.y + height - scroll.offset == minOf(viewport.y + height, viewport.bottom))
    }
    check(scroll.offset == 0)
    layout.fitProperties(cap * 2, scroll)
    val row = Column(layout.propertyBounds).row(dock.control)
    val field = Column.field(row, 0)
    val folder = field.right(row.h)
    check(folder.right == row.right && field.trim(row.h + 4).right + 4 == folder.x)
    val sliderBox = field.trim(6 + field.w / 2)
    check(sliderBox.w >= 56 && sliderBox.right < folder.x)
    val slider = SliderLayout(sliderBox)
    for (x in listOf(-1.0, slider.track.x.toDouble(), slider.track.cx.toDouble(), slider.track.right.toDouble(), dock.bounds.right.toDouble())) {
        val fraction = slider.fraction(x)
        val thumb = slider.handle(fraction)
        check(thumb.intersect(sliderBox) == thumb && thumb.intersect(folder).empty)
        if (x <= slider.track.x) check(fraction == 0.0)
        if (x >= slider.track.right) check(fraction == 1.0)
    }
}

private fun historyHeightChecks() {
    val view = Viewport(640, 400, 1600, 4)
    val layout = EditorLayout(view)
    val scroll = ScrollState()
    val room = view.screen.inset(EditorLayout.MARGIN)
    layout.show(Page.HISTORY)
    for (entries in listOf(1, 2, 129, 3)) {
        val list = layout.fitHistory(entries, scroll)
        val count = minOf(entries, (room.h - MenuStyle.INSETS) / EditorLayout.HISTORY_ROW)
        check(list == layout.content.panelInset())
        check(list.h == count * EditorLayout.HISTORY_ROW && layout.content.h == list.h + MenuStyle.INSETS)
        check(scroll.visible == count)
        check(scroll.limit == entries - count && scroll.offset <= scroll.limit)
        scroll.move(Int.MAX_VALUE)
    }
}

private fun textControlChecks() {
    for (viewport in gameViews(2560, 1600)) {
        for ((label, advance) in listOf("播放" to 18, "CTRL+S" to 36, "Time" to 24)) {
            val preferred = viewport.textPixels(1.35f)
            for (width in 16..160) {
                val box = Box(17, 13, width, 22)
                val unit = viewport.fitText(box, advance, preferred)
                val available = viewport.pixel(box.right) - viewport.pixel(box.x)
                check(unit in 1..preferred)
                check(advance * unit <= available || unit == 1)
                val byHeight = viewport.pixels(box).h / 9
                check(unit == minOf(preferred, available / advance, byHeight).coerceAtLeast(1)) { "$label at $width" }
            }
        }
    }
}
