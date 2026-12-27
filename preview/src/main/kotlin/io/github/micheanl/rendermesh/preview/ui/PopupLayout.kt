package io.github.micheanl.rendermesh.preview.ui

internal class PopupLayout(
    screen: Box, anchor: Box, count: Int, searchable: Boolean, total: Int = count,
    beside: Boolean = false, minContentWidth: Int = 0, minRowHeight: Int = 0,
) {
    companion object {
        const val LABEL_SPACE = 96
    }

    val panel: Box
    val search: Box
    val listBackground: Box
    val list: Box
    val page: Int

    init {
        val edge = minOf(6, screen.w / 8, screen.h / 8)
        val bounds = screen.inset(edge)
        val required = minContentWidth.coerceIn(0, bounds.w) + 2 * MenuStyle.BORDER
        val width = maxOf(required, anchor.w, if (searchable || anchor.w == 0) 264 else 216).coerceAtMost(bounds.w)
        val side = beside && anchor.right + 6 + width <= bounds.right
        val left = when {
            side -> anchor.right + 6
            anchor.x + width <= bounds.right -> anchor.x
            else -> anchor.right - width
        }
        val x = left.coerceIn(bounds.x, bounds.right - width)
        val below = (bounds.bottom - anchor.bottom - 2).coerceIn(0, bounds.h)
        val above = (anchor.y - bounds.y - 2).coerceIn(0, bounds.h)
        val findHeight = if (searchable) minOf(32, bounds.h / 2) else 0
        val inset = minOf(MenuStyle.INSETS, (bounds.h - findHeight - 1).coerceAtLeast(0))
        val chrome = findHeight + inset
        val desired = total.coerceIn(1, 14)
        val standard = maxOf(28, minRowHeight)
        val flip = !side && below < chrome + desired * standard && above > below
        val room = if (side) bounds.h else if (flip) above else below
        val rowHeight = minOf(standard, if (room - chrome >= 16) room - chrome else bounds.h - chrome)
        val capacity = ((room - chrome) / rowHeight).coerceIn(1, desired)
        page = minOf(capacity, count.coerceAtLeast(1))
        val height = chrome + page * rowHeight
        val top = when {
            side -> anchor.y
            flip -> anchor.y - 2 - height
            else -> anchor.bottom + 2
        }
        panel = Box(x, top.coerceIn(bounds.y, bounds.bottom - height), width, height)
        val searchHeight = (findHeight - 4).coerceAtLeast(0)
        search = panel.row(if (flip) panel.h - searchHeight else 0, searchHeight)
        listBackground = panel.row(if (flip) 0 else findHeight, page * rowHeight + inset)
        list = listBackground.panelInset()
    }

    fun row(index: Int) = list.row(index * (list.h / page), list.h / page)
}
