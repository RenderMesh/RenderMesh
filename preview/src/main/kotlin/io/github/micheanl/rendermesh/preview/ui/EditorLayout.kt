package io.github.micheanl.rendermesh.preview.ui

import io.github.micheanl.rendermesh.preview.ui.combine.ToolRailLayout

internal enum class Page(private val textKey: String) {
    SCENE("docking.scene"),
    TREE("docking.hierarchy"),
    INSPECTOR("page.inspector"),
    HISTORY("docking.history"),
    RENDER("editorsettings.render"),
    PHYSICS("section.physics");
    val title get() = tr(textKey)
}

internal class EditorLayout(view: Viewport) {
    private val trail = ArrayDeque<Page>()
    private var opened = Page.SCENE
    private var objectCount = 0
    var selected = false
        private set
    private var panelHeight = 0
    var clean = false
        private set
    val page get() = if (clean) Page.SCENE else opened
    var viewport = view.screen
        private set
    var content = empty
        private set
    val scenePage get() = !clean && (opened == Page.SCENE || opened == Page.TREE)
    val objectsVisible get() = page == Page.TREE
    var strip = ToolRailLayout(view)
        private set
    val panelWidth get() = minOf((viewport.w / 4).coerceIn(384, 456), viewport.w / 2 - strip.right - MARGIN)
    private val dock get() = viewport.inset(MARGIN).after(strip.right).left(panelWidth)
    var inspector = InspectorDock(view, dock)
        private set
    var listRows = 1
        private set
    var tree = empty
        private set
    var selection = empty
        private set
    val filterBar get() = if (tree.empty) empty else tree.row(0, MenuStyle.ROW)
    val options get() = filterBar.right(ACTION_WIDTH)
    val scope get() = filterBar.trim(ACTION_STEP).let { bar ->
        bar.right((bar.w - 166 - ACTION_GAP).coerceIn(77, 114))
    }
    val scopeIcon get() = scope.w >= 104
    val search get() = filterBar.trim(ACTION_STEP + scope.w + ACTION_GAP)
    val treeBody get() = tree.row(BODY_TOP, tree.h - BODY_TOP)
    val list get() = if (objectsVisible) treeBody.panelInset() else empty
    val selectionBar get() = if (selection.empty) empty else selection.row(0, MenuStyle.ROW)
    val selectionBody get() = selection.row(BODY_TOP, selection.h - BODY_TOP)
    val selectionModel get() = selectionBar.left(ACTION_WIDTH)
    val selectionFocus get() = selectionBar.after(ACTION_STEP).left(ACTION_WIDTH)
    val selectionGround get() = selectionBar.trim(ACTION_STEP).right(ACTION_WIDTH)
    val selectionReset get() = selectionBar.right(ACTION_WIDTH)

    init { arrange() }

    val feedbackBottom get() = viewport.bottom - 14

    fun tabTogglesTree(focus: String?) = scenePage && focus == null

    fun onTool(x: Double, y: Double) = !clean && strip.actionAt(x, y, selected) != null

    fun barButton(index: Int) = strip.targets[index]

    private fun fieldRow(row: Int) = if (selection.empty) empty else selectionBody.panelInset().row(row * FIELD_STEP, FIELD_HEIGHT)
    fun fieldLabel(row: Int) = fieldRow(row).left(FIELD_HEIGHT)

    fun field(index: Int): Box {
        val row = when (index) {
            in 0..2 -> 0
            in 6..8 -> 1
            in 3..5 -> 2
            else -> 3
        }
        val values = fieldRow(row).after(FIELD_HEIGHT + GAP)
        return if (index == 9) values else values.cell(index % 3, 3, 4)
    }

    fun scrollWhileEditing(field: String, x: Double, y: Double) = field == "filter" && tree.contains(x, y)

    fun blocksGizmo(x: Double, y: Double) = onTool(x, y) || at(x, y) != Page.SCENE

    var drawer: Box? = null
    val cameraArea: Box get() {
        val left = when {
            clean -> viewport.x
            content.empty -> strip.right
            else -> content.right
        }
        val right = drawer?.x?.coerceIn(left, viewport.right) ?: viewport.right
        return Box(left, viewport.y, right - left, viewport.h)
    }

    val propertyBounds get() = inspector.inner

    fun fitProperties(height: Int, scroll: ScrollState) {
        inspector.fit(height)
        if (page.docked) content = inspector.bounds
        scroll.measure(height, inspector.inner.h)
    }

    fun fitHistory(entries: Int, scroll: ScrollState): Box {
        val height = entries * HISTORY_ROW
        if (panelHeight != height) {
            panelHeight = height
            arrange()
        }
        val list = content.panelInset()
        scroll.measure(entries, list.h / HISTORY_ROW)
        return list
    }

    fun measureObjects(count: Int, hasSelection: Boolean = true) {
        if (objectCount == count && selected == hasSelection) return
        objectCount = count
        selected = hasSelection
        if (scenePage) arrange()
    }

    fun row(index: Int) = list.row(index * ROW_HEIGHT, ROW_HEIGHT - 2)
    fun rowAt(x: Double, y: Double): Int? {
        if (!objectsVisible || !list.contains(x, y)) return null
        val index = (y.toInt() - list.y) / ROW_HEIGHT
        return index.takeIf { it < objectCount && row(it).contains(x, y) }
    }

    fun at(x: Double, y: Double) = when {
        tree.contains(x, y) -> Page.TREE
        selection.contains(x, y) -> Page.INSPECTOR
        content.contains(x, y) -> page
        else -> Page.SCENE
    }

    fun show(target: Page) {
        trail.clear()
        activate(target)
    }

    fun open(target: Page) {
        when {
            target == Page.SCENE -> trail.clear()
            target == opened -> Unit
            target in trail -> trail.subList(trail.indexOf(target), trail.size).clear()
            opened != Page.SCENE -> trail.addLast(opened)
        }
        activate(target)
    }

    private fun activate(target: Page) {
        if (target != opened) panelHeight = 0
        opened = target
        clean = false
        arrange()
    }

    fun switchDock(target: Page) {
        require(page.docked && target.docked)
        activate(target)
    }

    fun toggleObjects() = show(if (objectsVisible) Page.SCENE else Page.TREE)

    fun toggleClean() {
        clean = !clean
        arrange()
    }

    fun dismiss(): Boolean {
        when {
            clean -> toggleClean()
            page != Page.SCENE -> activate(trail.removeLastOrNull() ?: Page.SCENE)
            else -> return false
        }
        return true
    }

    fun resize(view: Viewport) {
        viewport = view.screen
        drawer = null
        strip = ToolRailLayout(view)
        inspector = InspectorDock(view, dock)
        arrange()
    }

    private fun arrange() {
        val side = dock
        val reserve = if (selected) SELECTION_HEIGHT + GAP else 0
        val capacity = (side.h - TREE_HEADER - FOOT - reserve) / ROW_HEIGHT
        listRows = objectCount.coerceIn(1, capacity.coerceAtLeast(1))
        tree = if (objectsVisible) side.row(0, TREE_HEADER + ROW_HEIGHT * listRows + FOOT) else empty
        selection = if (objectsVisible && selected) side.row(tree.h + GAP, SELECTION_HEIGHT) else empty
        content = when (page) {
            Page.SCENE -> empty
            Page.TREE -> tree
            Page.HISTORY -> {
                val available = (side.h - MenuStyle.INSETS) / HISTORY_ROW * HISTORY_ROW
                side.row(0, MenuStyle.INSETS + minOf(panelHeight, available))
            }
            Page.INSPECTOR, Page.RENDER, Page.PHYSICS -> inspector.bounds
        }
    }

    companion object {
        const val MARGIN = 8
        const val GAP = 6
        private const val ACTION_WIDTH = MenuStyle.ROW
        private const val ACTION_GAP = 3
        private const val ACTION_STEP = ACTION_WIDTH + ACTION_GAP
        private const val BODY_TOP = MenuStyle.ROW + 4
        private const val FOOT = MenuStyle.BOTTOM
        private const val FIELD_HEIGHT = 28
        private const val FIELD_STEP = FIELD_HEIGHT + 4
        private const val SELECTION_HEIGHT = BODY_TOP + MenuStyle.INSETS + 3 * FIELD_STEP + FIELD_HEIGHT
        const val TREE_HEADER = BODY_TOP + MenuStyle.TOP
        const val ROW_HEIGHT = 29
        const val HISTORY_ROW = 24
        private val empty = Box(0, 0, 0, 0)
    }
}
