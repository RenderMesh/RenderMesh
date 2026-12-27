package io.github.micheanl.rendermesh.preview.ui.panels

import io.github.micheanl.rendermesh.preview.commands.Command
import io.github.micheanl.rendermesh.preview.commands.Keymap
import io.github.micheanl.rendermesh.preview.editor.EditorScreen
import io.github.micheanl.rendermesh.preview.scene.Placement
import io.github.micheanl.rendermesh.preview.ui.*

internal fun EditorScreen.hierarchyMenu(at: Box) {
    menu(at, tr("hierarchy")) {
        add(Popup.Entry(tr("search"), Keymap.label(Command.FIND, scene.settings.bindings), icon = Glyph.SEARCH) { search() })
        if (listing.filter.isNotEmpty()) add(Popup.Entry(tr("clear"), icon = Glyph.CLEAR) { clearFilter() })
        add(Popup.Entry(tr("sort.name"), icon = Glyph.SORT, checked = { preferences.byName }) {
            settings(preferences.copy(byName = !preferences.byName))
        })
    }
}

internal fun EditorScreen.panelMenu(at: Box) {
    menu(at, tr("control.panels")) {
        add(Popup.Entry(Page.HISTORY.title, Keymap.label(Command.HISTORY, scene.settings.bindings), icon = Glyph.HISTORY) {
            togglePanel(Page.HISTORY)
        })
        add(Popup.Entry(tr("settings"), Keymap.label(Command.SETTINGS, scene.settings.bindings), icon = Glyph.SETTINGS) { options(at) })
        add(Popup.Entry(tr("more.tools"), icon = Glyph.MORE) { moreTools(at) })
    }
}

internal fun EditorScreen.objectMenu(at: Box, item: Placement? = draft) {
    if (item == null) {
        if (scene.canEdit) addMenu(at)
        return
    }
    menu(at, item.name) {
        fun shortcut(command: Command) = Keymap.label(command, scene.settings.bindings)
        add(Popup.Entry(Command.FOCUS.label, shortcut(Command.FOCUS), icon = Glyph.FOCUS) { focusSelection() })
        add(Popup.Entry(Command.GROUP.label, shortcut(Command.GROUP), icon = Glyph.GROUP, enabled = scene.canEdit) { groupSelection() })
        if (item.group.isNotEmpty()) add(Popup.Entry(tr("nav.ungroup"), icon = Glyph.UNGROUP, enabled = scene.canEdit) { actions.submit("ungroup") })
        add(Popup.Entry(tr("rename"), shortcut(Command.RENAME), icon = Glyph.RENAME, enabled = scene.canEdit) { rename(item) })
        add(Popup.Entry(tr("visibility"), icon = Glyph.VISIBILITY, enabled = scene.canEdit, checked = { scene.item(item.id)?.enabled == true }) { scene.item(item.id)?.let(::visible) })
        add(Popup.Entry(tr(if (preferences.local) "local" else "global.space"), icon = if (preferences.local) Glyph.LOCAL else Glyph.WORLD) {
            settings(preferences.copy(local = !preferences.local))
        })
        add(Popup.Entry(tr("copy"), shortcut(Command.COPY), icon = Glyph.COPY) { clipboardAction("copy") })
        add(Popup.Entry(tr("paste"), shortcut(Command.PASTE), icon = Glyph.PASTE, enabled = canPaste) { actions.submit("paste") })
        add(Popup.Entry(tr("duplicate"), shortcut(Command.DUPLICATE), icon = Glyph.DUPLICATE, enabled = scene.canEdit) { duplicate(item) })
        add(Popup.Entry(tr("locate"), icon = Glyph.LOCATE, enabled = canTravel()) { travel(item) })
        add(Popup.Entry(tr("delete"), shortcut(Command.DELETE), icon = Glyph.DELETE, enabled = scene.canEdit) { confirmRemove(item, at) })
    }
}

internal fun EditorScreen.options(anchor: Box) {
    menu(anchor, tr("settings")) {
        add(Popup.Entry(tr("keymap"), icon = Glyph.KEYBOARD) { keymap(anchor) })
        add(Popup.Entry(tr("previewscreen.overlays"), icon = Glyph.OVERLAYS, checked = { preferences.overlays }) { settings(preferences.copy(overlays = !preferences.overlays)) })
        add(Popup.Entry(tr("previewscreen.gizmos"), icon = Glyph.MOVE, checked = { preferences.handles }) { settings(preferences.copy(handles = !preferences.handles)) })
    }
}
