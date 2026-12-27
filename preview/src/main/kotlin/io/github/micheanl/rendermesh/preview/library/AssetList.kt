package io.github.micheanl.rendermesh.preview.library

import io.github.micheanl.rendermesh.preview.ui.Box
import io.github.micheanl.rendermesh.preview.ui.MenuStyle
import io.github.micheanl.rendermesh.preview.ui.ScrollState
import kotlin.math.roundToInt

internal class AssetList(initial: AssetKind) {
    data class Entry(val path: String, val label: String, val file: AssetFile? = null)

    enum class Order { NAME, TYPE, SIZE, MODIFIED }

    private val scroll = ScrollState()
    private var files: List<AssetFile> = emptyList()
    private var presented: Entry? = null
    var folder = ""
        private set
    var query = ""
        private set
    var only: AssetKind? = initial
        private set
    var flat = false
        private set
    var order = Order.NAME
        private set
    var reverse = false
        private set
    var rows: List<Entry> = emptyList()
        private set
    var index = -1
        private set
    var columns = 1
        private set
    private var lines = 1
    val current get() = rows.getOrNull(index)
    val confirmed get() = current?.takeIf { it == presented }
    val first get() = scroll.offset * columns
    val page get() = lines * columns
    val end get() = minOf(rows.size, first + page)
    val root get() = folder.isEmpty() && query.isEmpty()

    fun load(data: List<AssetFile>) {
        files = data
        if (folder.isNotEmpty()) {
            val prefix = "$folder/"
            if (files.none { it.path.startsWith(prefix) }) folder = ""
        }
        rebuild()
    }

    fun navigate(path: String) {
        val selected = when {
            path == folder -> current?.path
            path.isEmpty() -> folder.substringBefore('/')
            folder.startsWith("$path/") -> "$path/" + folder.removePrefix("$path/").substringBefore('/')
            else -> null
        }
        folder = path
        query = ""
        rebuild(selected)
    }

    fun search(text: String) {
        val filter = text.trim().replace('\\', '/')
        if (query == filter) return
        val refine = query.isNotEmpty() && filter.startsWith(query, ignoreCase = true)
        query = filter
        if (refine) {
            rows = rows.filter { matches(it.path, it.label) }
            resetSelection(null)
        } else rebuild(null)
    }

    private fun matches(path: String, relative: String): Boolean {
        if (query.isEmpty()) return true
        if ('/' !in query && ':' !in query) return path.contains(query, ignoreCase = true)
        return relative.contains(query, true) || path.reference().contains(query, true)
    }

    fun toggle(kind: AssetKind) = filterBy(kind.takeUnless { it == only })

    fun filterBy(kind: AssetKind?) {
        if (only == kind) return
        only = kind
        rebuild()
    }

    fun flatten() {
        flat = !flat
        rebuild()
    }

    fun cycleOrder() = sortBy(Order.entries[(order.ordinal + 1) % Order.entries.size])

    fun sortBy(value: Order, descending: Boolean = reverse) {
        if (order == value && reverse == descending) return
        order = value
        reverse = descending
        rebuild()
    }

    fun reverseOrder() = sortBy(order, !reverse)

    private fun rebuild(focus: String? = current?.path) {
        val prefix = if (folder.isEmpty()) "" else "$folder/"
        val folders = linkedSetOf<String>()
        val items = ArrayList<AssetFile>()
        for (file in files) {
            if (!file.path.startsWith(prefix)) continue
            val name = file.path.substring(prefix.length)
            val allowed = only == null || file.kind == only
            if (!flat && query.isEmpty() && '/' in name) {
                if (allowed || only != AssetKind.FILE && file.kind != AssetKind.FILE) folders.add(name.substringBefore('/'))
            } else if (allowed && matches(file.path, name)) {
                items.add(file)
            }
        }
        val byName = compareBy<AssetFile, String>(String.CASE_INSENSITIVE_ORDER) { it.name }
        val sorting = when (order) {
            Order.NAME -> byName
            Order.TYPE -> compareBy<AssetFile, String>(String.CASE_INSENSITIVE_ORDER) { it.name.substringAfterLast('.', "") }.then(byName)
            Order.SIZE -> compareBy<AssetFile> { it.size }.then(byName)
            Order.MODIFIED -> compareBy<AssetFile> { it.modified }.then(byName)
        }
        items.sortWith(if (reverse) sorting.reversed() else sorting)
        rows = buildList {
            val folderOrder = if (reverse) String.CASE_INSENSITIVE_ORDER.reversed() else String.CASE_INSENSITIVE_ORDER
            for (name in folders.sortedWith(folderOrder)) add(Entry(prefix + name, "$name/"))
            for (file in items) add(Entry(file.path, file.path.substring(prefix.length), file))
        }
        resetSelection(focus)
    }

    private fun resetSelection(focus: String?) {
        scroll.reset()
        measure()
        val match = if (focus == null) -1 else rows.indexOfFirst { it.path == focus }
        select(match.coerceAtLeast(0))
    }

    fun layout(columns: Int, lines: Int) {
        if (this.columns == columns && this.lines == lines) return
        this.columns = columns
        this.lines = lines
        measure()
        if (index >= 0) scroll.reveal(index / columns, lines)
    }

    private fun measure() = scroll.measure(Math.ceilDiv(rows.size, columns), lines)

    fun select(next: Int) {
        index = if (rows.isEmpty()) -1 else next.coerceIn(0, rows.lastIndex)
        if (index >= 0) scroll.reveal(index / columns, lines)
    }

    fun markPresented() {
        presented = current
    }

    fun click(next: Int, doubleClick: Boolean): Boolean {
        if (next !in rows.indices) return false
        val confirm = doubleClick && index == next && confirmed != null
        select(next)
        return confirm
    }

    fun move(delta: Int) = select(index + delta)

    fun scrollBy(amount: Int) {
        if (index < 0) return
        scroll.move(scroll.offset + amount)
        if (index !in first until end) {
            val row = (index / columns).coerceIn(scroll.offset, scroll.offset + lines - 1)
            select(row * columns + index % columns)
        }
    }
}

internal class AssetBrowserLayout(
    screen: Box, private val grid: Boolean, showPreview: Boolean, size: Int,
    iconSize: Int = 14, open: Double = 1.0, showError: Boolean = false,
) {
    private val compact = screen.w < 640 || screen.h < 420
    private val gap = if (compact) 2 else 3
    private val margin = if (compact) 4 else 8
    private val width = minOf(maxOf(screen.w / 3, iconSize * 9, 400), 480, screen.w * 2 / 5)
    private val x = screen.right - ((width + margin) * open.coerceIn(0.0, 1.0)).roundToInt()
    val panel = Box(x, screen.y + margin, width, screen.h - 2 * margin)
    private val control = minOf(maxOf(if (compact) 24 else MenuStyle.ROW, iconSize + 6),
        (panel.w - 6 * gap) / 7, (panel.h - 6 * gap - 24) / 8)
    private val step = control + gap
    private val bar = panel.row(0, control)
    val back = bar.left(control)
    val home = bar.after(step).left(control)
    val refresh = bar.after(2 * step).left(control)
    val toggle = bar.after(3 * step).left(control)
    val filter = bar.trim(step * 2).right(control)
    val sort = bar.trim(step).right(control)
    val options = bar.right(control)
    val search = panel.row(step, control)
    private val panes = panel.row(2 * step, panel.h - 2 * step)
    val preview = panes.row(0, if (showPreview) minOf(panes.w, (panes.h - gap) * 2 / 5) else 0)
    val files = if (showPreview) panes.row(preview.h + gap, panes.h - preview.h - gap) else panes
    private val inside = files.inset(4)
    val error = if (showError) inside.row(0, control) else inside
    val content = if (showError) inside.row(step, inside.h - step) else inside
    val stage = preview.inset(4)
    val line = control - 6
    val thumbnail = minOf(maxOf(size, iconSize), content.w - 24, content.h - line - 10).coerceAtLeast(1)
    private val rowHeight = if (grid) thumbnail + line + 10 else control + 2
    val lines = maxOf(1, content.h / rowHeight)
    val columns = if (grid) maxOf(1, (content.w + 6) / (thumbnail + 30)) else 1

    fun cell(index: Int) = content.row(index / columns * rowHeight, rowHeight - 2).cell(index % columns, columns, 6)

    fun image(cell: Box) = if (grid) cell.inset(4).row(0, thumbnail).centeredSquare(thumbnail)
        else cell.inset(6, 3).left(line)

    fun label(cell: Box, icon: Boolean) = if (grid) cell.inset(4).row(thumbnail, line)
        else cell.inset(6, 3).after(if (icon) line + 4 else 0)
}

internal fun AssetKind.previewDelay(picker: Boolean) = if (picker && this == AssetKind.IMAGE) 0L else 170_000_000L

internal fun Box.fitTexture(width: Int, height: Int): Box {
    val scale = minOf(w.toDouble() / width, h.toDouble() / height)
    val fittedW = (width * scale).roundToInt().coerceAtLeast(1)
    val fittedH = (height * scale).roundToInt().coerceAtLeast(1)
    return Box(cx - fittedW / 2, cy - fittedH / 2, fittedW, fittedH)
}
