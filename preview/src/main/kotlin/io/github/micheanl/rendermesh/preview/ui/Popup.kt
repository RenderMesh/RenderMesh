package io.github.micheanl.rendermesh.preview.ui

internal class Popup(
    private val title: String, val anchor: Box,
    private val entries: List<Entry>, initial: Int = 0, val search: LineInput? = null,
    private val beside: Boolean = false,
) {
    class Entry(
        val label: String, val shortcut: String = "",
        val enabled: Boolean = true, val checked: (() -> Boolean)? = null, val icon: Glyph? = null, val run: () -> Unit,
    ) {
        val keys = KeyChord.parse(shortcut)
    }

    private val openedAt = System.nanoTime()
    private val withIcons = entries.any { it.icon != null }
    private val widest = entries.maxByOrNull { it.keys?.width ?: 0 }?.keys
    private val scroll = ScrollState()
    private var cursor = entries.enabledIndex(initial)
    private var shown = entries
    private var query = ""
    val description: String
        get() {
            val label = shown.getOrNull(cursor)?.label ?: tr("popup.no_matches")
            return if (title.isBlank()) label else "$title  $label"
        }

    private fun List<Entry>.enabledIndex(preferred: Int): Int =
        if (getOrNull(preferred)?.enabled == true) preferred else indexOfFirst { it.enabled }.coerceAtLeast(0)

    fun step(delta: Int) {
        if (shown.isEmpty() || delta == 0) return
        val direction = if (delta < 0) -1 else 1
        var next = Math.floorMod(cursor + delta, shown.size)
        while (next != cursor && !shown[next].enabled) next = Math.floorMod(next + direction, shown.size)
        cursor = next
    }

    fun invoke(index: Int = cursor, close: () -> Unit) {
        val entry = shown.getOrNull(index) ?: return
        if (!entry.enabled) return
        cursor = index
        if (entry.checked == null) close()
        entry.run()
    }

    fun filter(text: String = search?.value.orEmpty()) {
        val value = text.trim()
        if (value == query) return
        query = value
        val current = shown.getOrNull(cursor)
        shown = if (value.isEmpty()) entries else entries.filter { it.label.contains(value, true) }
        val same = current?.let(shown::indexOf) ?: -1
        cursor = shown.enabledIndex(same)
        scroll.reset()
    }

    fun visibleRows(page: Int): IntRange {
        scroll.measure(shown.size, page)
        scroll.reveal(cursor, page)
        return scroll.offset until minOf(shown.size, scroll.offset + page)
    }

    fun layout(view: Viewport): PopupLayout {
        val chordWidth = widest?.widthIn(view) ?: 0
        val iconSpace = maxOf(22, view.span(16)) + 6
        val minimum = if (withIcons) maxOf(237, chordWidth + PopupLayout.LABEL_SPACE + iconSpace)
            else if (chordWidth > 0) chordWidth + PopupLayout.LABEL_SPACE else 0
        val rowHeight = view.span(if (withIcons) 18 else 16) + 2
        return PopupLayout(view.screen, anchor, shown.size, search != null, entries.size,
            beside, minimum, rowHeight)
    }

    fun paint(c: EditorCanvas, close: () -> Unit) {
        val layout = layout(c.view)
        c.hit("dismiss", c.view.screen, "", focusable = false, click = close)
        c.block(layout.panel)
        c.reveal(layout.panel, anchor, openedAt) { content(c, layout, close) }
    }

    private fun content(c: EditorCanvas, layout: PopupLayout, close: () -> Unit) {
        c.skin(layout.listBackground, Surface.PANEL)
        if (search != null) {
            c.searchField("popup.search", layout.search, search.value, search, tr("search"), onClear = {
                search.box.value = ""
                filter()
            }, onFocus = { search.focus(true) })
        }
        c.clipped(layout.list) {
            if (shown.isEmpty()) c.caption(tr("popup.no_matches"), layout.row(0), theme.muted, Align.CENTER)
            for (i in visibleRows(layout.page)) {
                val row = layout.row(i - scroll.offset)
                val entry = shown[i]
                c.menuItem("option$i", row, entry.label, entry.shortcut, entry.enabled, i == cursor,
                    entry.checked?.invoke(), entry.icon, keys = entry.keys) { invoke(i, close) }
            }
        }
    }
}
