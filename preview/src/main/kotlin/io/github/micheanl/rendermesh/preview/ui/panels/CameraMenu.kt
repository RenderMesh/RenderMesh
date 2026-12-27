package io.github.micheanl.rendermesh.preview.ui.panels

import io.github.micheanl.rendermesh.preview.commands.Command
import io.github.micheanl.rendermesh.preview.commands.Keymap
import io.github.micheanl.rendermesh.preview.editor.EditorScreen
import io.github.micheanl.rendermesh.preview.ui.Box
import io.github.micheanl.rendermesh.preview.ui.Glyph
import io.github.micheanl.rendermesh.preview.ui.Popup.Entry
import io.github.micheanl.rendermesh.preview.ui.tr
import io.github.micheanl.rendermesh.preview.viewport.CameraAction

internal fun EditorScreen.cameraMenu(at: Box) {
    menu(at, tr("camera")) {
        val selected = scene.selection.isNotEmpty()
        add(Entry(tr("nav.focus"), Keymap.label(Command.FOCUS, scene.settings.bindings), icon = Glyph.FOCUS, enabled = selected) { focusSelection() })
        for (action in CameraAction.entries) {
            add(Entry(tr("nav." + action.name.lowercase()), icon = Glyph.valueOf(action.name), enabled = selected || viewCamera.active) {
                cameraTool(action)
            })
        }
        for (mode in listOf("front", "side", "top", "ortho", "perspective", "next", "free")) {
            val enabled = mode != "next" || scene.primary?.let(scene::model)?.cameras?.isNotEmpty() == true
            val active = mode == "ortho" && viewCamera.orthographic || mode == "perspective" && !viewCamera.orthographic
            add(Entry(tr("console.camera.$mode"), if (active) tr("nav.current") else "", icon = Glyph.valueOf(mode.uppercase()), enabled = enabled) {
                viewCamera.set(mode)
            })
        }
        add(Entry(tr("nav.bookmarks"), icon = Glyph.BOOKMARK) { bookmarkMenu(at) })
        add(Entry(tr("nav.hide"), Keymap.label(Command.MAXIMIZE, scene.settings.bindings), icon = Glyph.HIDDEN) { toggleClean() })
    }
}

private fun EditorScreen.bookmarkMenu(at: Box) {
    val names = scene.settings.bookmarks.keys.sorted()
    menu(at, tr("nav.bookmarks"), searchable = names.size > 7) {
        add(Entry(tr("nav.bookmarkSave"), icon = Glyph.SAVE) {
            ask(tr("nav.bookmarkName"), "") { name ->
                if (name.isBlank() || name.length > 64 || name in names || name.any { it.isISOControl() }) false
                else {
                    viewCamera.bookmark("save", name)
                    true
                }
            }
        })
        for (name in names) add(Entry(name, icon = Glyph.BOOKMARK) {
            menu(at, name) {
                add(Entry(tr("nav.bookmarkLoad"), icon = Glyph.CAMERA) { viewCamera.bookmark("load", name) })
                add(Entry(tr("delete"), icon = Glyph.DELETE) {
                    menu(at) {
                        add(Entry(tr("cancel")) {})
                        add(Entry(tr("previewscreen.delete", name), icon = Glyph.DELETE) { viewCamera.bookmark("delete", name) })
                    }
                })
            }
        })
    }
}
