package io.github.micheanl.rendermesh.preview.ui

import kotlin.math.abs
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal fun popupChecks() {
    popupBounds()
    popupRows()
    popupSelection()
    sliderPositions()
}

private fun popupBounds() {
    val screen = Box(0, 0, 1120, 680)
    for (anchor in EditorLayout(Viewport(1120, 680)).strip.targets) {
        val popup = PopupLayout(screen, anchor, 30, true, beside = true)
        check(popup.panel.x == anchor.right + 6 && popup.panel.intersect(screen) == popup.panel)
        check(popup.panel.intersect(anchor).empty)
    }
    val top = Box(90, 30, 364, 28)
    val below = PopupLayout(screen, top, 4, false)
    check(below.panel.x == top.x && below.panel.w == top.w && below.panel.y > top.bottom)
    check(PopupLayout(screen, top, 3, false, minContentWidth = 480).list.w >= 480)
    check(PopupLayout(screen, top, 3, false, minContentWidth = 100).panel.w == top.w)
    check(PopupLayout(screen, top, 3, false, minContentWidth = Int.MAX_VALUE).panel.w == screen.w - 12)
    val bottom = Box(920, 628, 160, 28)
    val above = PopupLayout(screen, bottom, 10000, true)
    check(above.panel.right == bottom.right && above.panel.bottom < bottom.y)
    check(above.page == 14 && above.panel.bottom == above.search.bottom)
    val filtered = PopupLayout(screen, bottom, 1, true, 10000)
    check(filtered.search == above.search && filtered.list.w == above.list.w)
    check(filtered.panel.bottom == above.panel.bottom && filtered.panel.h < above.panel.h)
    check(filtered.listBackground.bottom < filtered.search.y)
    val lower = PopupLayout(screen, top, 10000, true)
    val empty = PopupLayout(screen, top, 0, true, 10000)
    check(lower.search == empty.search && empty.search.bottom < empty.listBackground.y)
    check(empty.panel.y == lower.panel.y && empty.page == 1 && lower.search.y == lower.panel.y)
    for (width in listOf(5, 43, 150, 320, 1120, 2560)) for (height in listOf(1, 12, 48, 106, 120, 360, 680, 1600)) {
        val viewport = Box(10, 20, width, height)
        for (x in listOf(viewport.x, viewport.cx, viewport.right)) {
            for (y in listOf(viewport.y, viewport.cy, viewport.bottom)) {
                for (size in listOf(0, 1, 8, 14, 15, 10000)) {
                    val anchor = Box(x - 32, y - 12, 64, 24)
                    val menu = PopupLayout(viewport, anchor, size, true)
                    check(menu.panel.intersect(viewport) == menu.panel)
                    check(menu.page in 1..14)
                    check(menu.listBackground.w == menu.panel.w)
                    check(!menu.list.empty && menu.list.intersect(menu.listBackground) == menu.list)
                    val topInset = menu.list.y - menu.listBackground.y
                    val bottomInset = menu.listBackground.bottom - menu.list.bottom
                    check(topInset in 0..6 && bottomInset in 0..11)
                    if (height >= 120) check(topInset == 6 && bottomInset == 11)
                    if (height >= 360) check(menu.panel.intersect(anchor).empty)
                    val parts = listOf(menu.search, menu.listBackground).filterNot { it.empty }
                    for (part in parts) {
                        check(menu.panel.intersect(part) == part)
                        check(parts.count { !it.intersect(part).empty } == 1)
                    }
                    check(menu.row(0).y == menu.list.y)
                    check(menu.row(menu.page - 1).bottom == menu.list.bottom)
                }
            }
        }
    }
}

private fun popupRows() {
    val path = "/assets/combine/textures/gui/sprites/blackstone/widget_background_background_dark.png.mcmeta"
    val meta = checkNotNull(Popup::class.java.getResourceAsStream(path)).bufferedReader().use { Json.parseToJsonElement(it.readText()) }
    val border = meta.jsonObject.getValue("gui").jsonObject.getValue("scaling").jsonObject.getValue("border").jsonObject
    fun edge(name: String) = border.getValue(name).jsonPrimitive.int
    val screen = Box(0, 0, 1120, 680)
    val anchor = Box(12, 24, 28, 28)
    for (count in listOf(1, 9, 14, 15, 64)) {
        val layout = PopupLayout(screen, anchor, count, false, beside = true)
        check(layout.list.h == 28 * layout.page)
        check(layout.list.x - layout.listBackground.x == edge("left"))
        check(layout.listBackground.right - layout.list.right == edge("right"))
        check(layout.list.y - layout.listBackground.y == edge("top") + 2)
        check(layout.listBackground.bottom - layout.list.bottom == edge("bottom") + 2)
        check(layout.listBackground == layout.panel)
        val hits = (0 until layout.page).map(layout::row)
        fun hit(x: Int, y: Int) = hits.indexOfFirst { it.contains(x.toDouble(), y.toDouble()) }
        val x = layout.list.cx
        check(hit(x, layout.list.y - 1) == -1 && hit(x, layout.list.bottom) == -1)
        check(hit(x, layout.list.y) == 0 && hit(x, layout.list.bottom - 1) == layout.page - 1)
        for ((i, row) in hits.withIndex()) check(hit(layout.list.right - 1, row.cy) == i)
        var selected = -1
        val popup = Popup("", anchor, List(count) { i -> Popup.Entry("Row $i") { selected = i } }, count - 1)
        val first = popup.visibleRows(layout.page).first
        popup.invoke(first + hit(x, layout.list.y)) {}
        check(selected == first && popup.description == "Row $first")
        popup.invoke(first + hit(x, layout.list.bottom - 1)) {}
        check(selected == count - 1 && popup.description == "Row ${count - 1}")
    }
}

private fun popupSelection() {
    var chosen = -1
    var closed = 0
    val entries = List(10000) { i -> Popup.Entry("Node $i", enabled = i != 0) { chosen = i } }
    val anchor = Box(0, 0, 0, 0)
    for (initial in listOf(0, 1, 3)) {
        val menu = Popup("", anchor, entries, initial)
        menu.invoke {}
        check(chosen == maxOf(1, initial))
    }
    chosen = -1
    val popup = Popup("", anchor, entries, entries.lastIndex)
    check(popup.visibleRows(8) == 9992..9999)
    popup.step(1)
    check(popup.description == "Node 1" && 1 in popup.visibleRows(8))
    popup.step(-1)
    check(popup.description == "Node 9999" && 9999 in popup.visibleRows(3))
    popup.filter("  NODE 99  ")
    check(popup.description == "Node 9999")
    popup.filter("none")
    check(popup.visibleRows(6).isEmpty())
    popup.step(1)
    popup.invoke { closed++ }
    check(chosen == -1 && closed == 0)
    popup.filter("Node 17")
    check(popup.description == "Node 17")
    popup.filter("")
    popup.invoke { closed++ }
    check(chosen == 17 && closed == 1)
    val disabled = Popup("Actions", popup.anchor, listOf(entries.first()))
    check(disabled.description == "Actions  Node 0")
    disabled.step(-1)
    disabled.invoke { closed++ }
    check(chosen == 17 && closed == 1)
    var flag = false
    val toggle = Popup("", popup.anchor, listOf(Popup.Entry("Toggle", checked = { flag }) { flag = !flag }))
    toggle.invoke { closed++ }
    check(flag && closed == 1)
}

private fun sliderPositions() {
    for (w in listOf(9, 47, 104, 350)) for (h in listOf(12, 16, 22, 24, 32)) {
        val area = Box(27, 41, w, h)
        val layout = SliderLayout(area)
        check(layout.handle(-1.0).x == area.x && layout.handle(2.0).right == area.right)
        check(layout.fraction(area.x - 1.0) == 0.0 && layout.fraction(area.right + 1.0) == 1.0)
        for (i in 0..100) {
            val fraction = i / 100.0
            val handle = layout.handle(fraction)
            check(handle.intersect(area) == handle)
            val read = layout.fraction(handle.cx.toDouble())
            check(abs(read - fraction) * layout.track.w <= 0.500001)
        }
    }
}
