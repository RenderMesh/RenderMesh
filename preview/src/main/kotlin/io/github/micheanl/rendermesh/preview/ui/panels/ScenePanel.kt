package io.github.micheanl.rendermesh.preview.ui.panels

import io.github.micheanl.rendermesh.preview.commands.Command
import io.github.micheanl.rendermesh.preview.commands.Keymap
import io.github.micheanl.rendermesh.preview.editor.EditorScreen
import io.github.micheanl.rendermesh.preview.library.Slot
import io.github.micheanl.rendermesh.preview.physics.physicsPanel
import io.github.micheanl.rendermesh.preview.scene.Category
import io.github.micheanl.rendermesh.preview.scene.Panel
import io.github.micheanl.rendermesh.preview.ui.*
import io.github.micheanl.rendermesh.preview.ui.Popup.Entry
import io.github.micheanl.rendermesh.preview.ui.combine.ToolAction
import io.github.micheanl.rendermesh.preview.ui.combine.ToolRailState
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale

private val decimals = DecimalFormat("0.00", DecimalFormatSymbols.getInstance(Locale.ROOT))
internal fun fieldNumber(value: Double) = decimals.format(value).let { if (it == "-0.00") "0.00" else it }
private val categories = listOf(Category.WORLD, Category.BLOCK, Category.ITEM)
private val Category.icon get() = when (this) {
    Category.WORLD -> Glyph.WORLD
    Category.BLOCK -> Glyph.BLOCK
    Category.ITEM -> Glyph.ITEM
    Category.DEBUG -> Glyph.MODEL
}

internal fun EditorScreen.addMenu(box: Box) {
    menu(box, tr("editor.add")) {
        for (value in categories) add(Entry(value.title, enabled = scene.canEdit, icon = value.icon) { addAs(value) })
    }
}

internal fun EditorScreen.drawInterface(c: EditorCanvas) {
    toolbar(c)
    when (layout.page) {
        Page.SCENE -> Unit
        Page.TREE -> {
            objectList(c)
            if (!layout.selection.empty) selectionPanel(c)
        }
        Page.HISTORY -> historyView(c)
        Page.PHYSICS -> physicsPanel(c)
        Page.INSPECTOR, Page.RENDER -> inspector(c, layout.page == Page.RENDER)
    }
}

internal fun EditorScreen.activateTool(action: ToolAction) {
    if (!action.enabled(scene.canEdit, layout.selected) || layout.clean || actions.locked) return
    val slot = layout.barButton(action.ordinal)
    when (action) {
        ToolAction.PROJECT -> projectMenu(slot)
        ToolAction.IMPORT_MODEL -> browse(Slot.MODEL, true)
        ToolAction.ADD -> addMenu(slot)
        ToolAction.MOVE, ToolAction.ROTATE, ToolAction.SCALE -> chooseTool(checkNotNull(action.tool))
        ToolAction.HIERARCHY -> toggleObjects()
        ToolAction.INSPECTOR, ToolAction.MATERIAL, ToolAction.PHYSICS, ToolAction.RENDER -> {
            if (action == ToolAction.current(layout.page, panel)) dismissPanel()
            else panel(checkNotNull(action.tab).panel)
        }
        ToolAction.CAMERA -> cameraMenu(slot)
        ToolAction.MENU -> panelMenu(slot)
        ToolAction.SAVE -> save()
        ToolAction.DONE -> onClose()
    }
}

private fun EditorScreen.toolbar(c: EditorCanvas) = with(c) {
    val current = ToolAction.current(layout.page, panel)
    val strip = ToolRailState(layout.strip, tool.takeIf { layout.selected }, scene.canEdit, interactive, current)
    combineHost.draw(c, strip)
    for (action in ToolAction.entries) {
        if (!strip.visible(action)) continue
        val box = layout.barButton(action.ordinal)
        if (!keyboard && !contains(box) && state.focus != "toolbar.$action") continue
        val key = when (action) {
            ToolAction.HIERARCHY -> if (layout.tabTogglesTree(state.focus)) "Tab" else ""
            ToolAction.DONE -> "F8"
            else -> action.command?.let { Keymap.label(it, scene.settings.bindings) }.orEmpty()
        }
        hit("toolbar.$action", box, action.label, strip.enabled(action), tip = true, shortcut = key) { activateTool(action) }
    }
}

private fun EditorScreen.objectList(c: EditorCanvas) = with(c) {
    val rows = listing.rows
    val scroll = listing.scroll
    block(layout.tree)
    skin(layout.treeBody, Surface.PANEL)
    searchField("tree.filter", layout.search, listing.filter, input.takeIf { inputField == "filter" },
        tr("search"), ::clearFilter, ::search)
    val scope = layout.scope
    dropdown("tree.scope", scope, listing.scope?.title ?: tr("all"), tr("editor.category"), icon = listing.scope?.icon?.takeIf { layout.scopeIcon }) {
        menu(scope, initial = categories.indexOf(listing.scope) + 1) {
            add(Entry(tr("all"), icon = Glyph.HIERARCHY) { category(null) })
            for (type in categories) add(Entry(type.title, icon = type.icon) { category(type) })
        }
    }
    iconButton("tree.options", layout.options, Glyph.MORE, tr("editor.more")) { hierarchyMenu(layout.options) }
    if (rows.isEmpty()) caption(tr("editor.empty"), layout.row(0), theme.muted, Align.CENTER)
    for (line in 0 until layout.listRows) {
        val id = rows.getOrNull(scroll.offset + line)?.id ?: break
        val item = scene.item(id) ?: continue
        val row = layout.row(line)
        val rename = input.takeIf { inputField == "rename.$id" }
        if (rename != null) {
            field(rename, row, invalid)
            continue
        }
        val selected = id in scene.selection
        val hasMenu = selected || contains(row) || keyboard || state.focus == "actions.$id"
        val name = if (item.group.isBlank()) item.name else item.group + "/" + item.name
        menuItem("object.$id", row.trim(30), name,
            "${listing.offsets.distance(item, listing.eye)} m", selected = selected,
            icon = if (item.enabled) item.category.icon else Glyph.HIDDEN) {
            selectRow(item, state.control || state.shift, state.doubleClick)
        }
        if (hasMenu) {
            val more = row.right(27)
            iconButton("actions.$id", more, Glyph.MORE, tr("editor.actions"), flat = true) {
                if (!selected) select(item)
                objectMenu(more, item)
            }
        }
    }
}

private fun EditorScreen.selectionPanel(c: EditorCanvas) = with(c) {
    val item = scene.primary?.let(scene::item) ?: return@with
    block(layout.selection)
    skin(layout.selectionBody, Surface.PANEL)
    iconButton("selection.model", layout.selectionModel, Glyph.FOLDER, tr("editor.model"), scene.canEdit) {
        browse(Slot.MODEL)
    }
    iconButton("selection.focus", layout.selectionFocus, Glyph.FOCUS, tr("editor.focus"),
        shortcut = Keymap.label(Command.FOCUS, scene.settings.bindings)) { focusSelection() }
    iconButton("selection.ground", layout.selectionGround, Glyph.GROUND, tr("editor.floor"),
        scene.canEdit && item.category != Category.ITEM) { snap(item) }
    iconButton("selection.reset", layout.selectionReset, Glyph.RESET, tr("reset"), scene.canEdit) { resetPose() }
    val pose = poses.display(item)
    fun vector(row: Int, first: Int, icon: Glyph) {
        glyph(icon, layout.fieldLabel(row), theme.axisLabel)
        for (i in first..first + 2) quickField(c, i, layout.field(i), displayValue(pose, i))
    }
    vector(0, 0, Glyph.MOVE)
    vector(1, 6, Glyph.ROTATE)
    vector(2, 3, Glyph.SCALE)
    val eye = if (item.enabled) Glyph.VISIBILITY else Glyph.HIDDEN
    iconButton("selection.visible", layout.fieldLabel(3), eye, tr("visibility"), scene.canEdit) {
        this@selectionPanel.visible(item)
    }
    quickField(c, 9, layout.field(9), item.values[9])
}

internal fun EditorScreen.inspectorFrame(c: EditorCanvas) = with(c) {
    val dock = layout.inspector
    val item = draft
    val editable = scene.canEdit && item != null
    block(dock.bounds)
    skin(dock.body, Surface.PANEL)
    iconButton("dock.back", dock.back, Glyph.BACK, tr("editor.back")) { dismissPanel() }
    for ((i, tab) in InspectorTab.header.withIndex()) {
        val selected = tab.selected(layout.page, panel)
        iconButton("dock.$tab", dock.tab(i), tab.icon, tab.panel.title, enabled = layout.selected, selected = selected) {
            if (!selected) panel(tab.panel)
        }
    }
    iconButton("dock.focus", dock.focus, Glyph.FOCUS, tr("editor.focus"), enabled = item != null,
        shortcut = Keymap.label(Command.FOCUS, scene.settings.bindings)) { focusSelection() }
    iconButton("dock.handles", dock.handles, if (preferences.handles) Glyph.VISIBILITY else Glyph.HIDDEN,
        tr("previewscreen.gizmos"), selected = preferences.handles) { settings(preferences.copy(handles = !preferences.handles)) }
    iconButton("dock.more", dock.more, Glyph.MORE, tr("editor.more")) {
        menu(dock.more) {
            add(Entry(tr("dock.copy"), icon = Glyph.COPY, enabled = item != null) { actions.submit("copy") })
            add(Entry(tr("dock.cut"), enabled = editable) { actions.submit("cut") })
            add(Entry(tr("dock.paste"), icon = Glyph.PASTE, enabled = canPaste) { actions.submit("paste") })
        }
    }
    iconButton("dock.delete", dock.delete, Glyph.DELETE, tr("previewscreen.delete2"), enabled = editable) {
        if (item != null) confirmRemove(item, dock.delete)
    }
}

private fun EditorScreen.historyView(c: EditorCanvas) = with(c) {
    val log = scene.history
    val previous = historyScroll.visible
    val list = layout.fitHistory(log.size + 1, historyScroll)
    val count = historyScroll.visible
    val frame = layout.content
    block(frame)
    skin(frame, Surface.PANEL)
    if (historyAt != log.cursor || previous != count) {
        historyScroll.reveal(log.cursor, count)
        historyAt = log.cursor
    }
    for (j in 0 until count) {
        val index = j + historyScroll.offset
        if (index > log.size) break
        val row = list.row(EditorLayout.HISTORY_ROW * j, EditorLayout.HISTORY_ROW - 1)
        menuItem("history$index", row, "$index   " + log.label(index), selected = index == log.cursor) { history(false, index) }
    }
}
