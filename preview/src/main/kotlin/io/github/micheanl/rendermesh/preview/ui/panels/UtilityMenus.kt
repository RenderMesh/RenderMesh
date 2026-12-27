package io.github.micheanl.rendermesh.preview.ui.panels

import io.github.micheanl.rendermesh.preview.commands.Invocation
import io.github.micheanl.rendermesh.preview.editor.EditorScreen
import io.github.micheanl.rendermesh.preview.ui.Box
import io.github.micheanl.rendermesh.preview.ui.Glyph
import io.github.micheanl.rendermesh.preview.ui.Popup.Entry
import io.github.micheanl.rendermesh.preview.ui.tr

private fun EditorScreen.toolAction(name: String, vararg args: String) = actions.submit(Invocation(name, args.asList()).text)

internal fun EditorScreen.moreTools(at: Box) {
    val macro = actions.recording.takeIf { scene.recordingName.isEmpty() }.orEmpty()
    menu(at, tr("more.tools")) {
        add(Entry(tr("more.debug"), icon = Glyph.DEBUG, enabled = macro.isEmpty()) { debugMenu(at) })
        if (macro.isEmpty()) {
            val available = scene.settings.macros.isNotEmpty() || scene.canEdit && actions.recording.isEmpty()
            add(Entry(tr("more.macros"), icon = Glyph.MACRO, enabled = available) { macroMenu(at) })
        } else {
            add(Entry(tr("more.stop", macro), icon = Glyph.STOP) { toolAction("macro", "stop") })
            add(Entry(tr("more.cancel"), icon = Glyph.CLEAR) {
                menu(at) {
                    add(Entry(tr("cancel")) {})
                    add(Entry(tr("replay.confirmDiscard", macro), icon = Glyph.DELETE) { toolAction("macro", "cancel") })
                }
            })
        }
        add(Entry(tr("more.scripts"), icon = Glyph.SCRIPT, enabled = scene.canEdit) { scriptMenu(at) })
    }
}

private fun EditorScreen.debugMenu(at: Box) {
    menu(at, tr("more.debug")) {
        for (key in listOf("stats", "bounds", "bones", "normals", "wire")) {
            add(Entry(tr("more.layer.$key"), checked = { debug.shown(key) }) { toolAction("debug", key) })
        }
        add(Entry(tr("more.disable")) { toolAction("debug", "off") })
    }
}

private fun EditorScreen.macroMenu(at: Box) {
    val macros = scene.settings.macros
    menu(at, tr("more.macros"), searchable = macros.size > 6) {
        add(Entry(tr("more.start"), icon = Glyph.ADD, enabled = scene.canEdit && actions.recording.isEmpty()) {
            val suggested = ProjectTitles(macros.keys.toList()).suggest(tr("more.default"))
            ask(tr("more.name"), suggested) { toolAction("macro", "start", it.trim()) }
        })
        for (name in macros.keys.sorted()) {
            add(Entry(name, icon = Glyph.MACRO) {
                menu(at, name) {
                    add(Entry(tr("console.run"), icon = Glyph.PLAY, enabled = scene.canEdit) { toolAction("macro", "play", name) })
                    add(Entry(tr("delete"), icon = Glyph.DELETE) {
                        menu(at) {
                            add(Entry(tr("cancel")) {})
                            add(Entry(tr("previewscreen.delete", name), icon = Glyph.DELETE) { toolAction("macro", "delete", name) })
                        }
                    })
                }
            })
        }
    }
}

private fun EditorScreen.scriptMenu(at: Box) {
    val library = scene.library
    val scripts = library.available.filter { it.path.endsWith(".rmcmd", true) }
    menu(at, tr("more.scripts"), searchable = scripts.size > 6) {
        add(Entry(tr("folder.open"), icon = Glyph.FOLDER) { openFolder(null) })
        add(Entry(tr("assetbrowser.refresh"), icon = Glyph.REFRESH) { library.refresh() })
        if (scripts.isEmpty()) {
            val message = when {
                !library.inventory.isDone -> "assetbrowser.reading"
                library.inventory.isCompletedExceptionally -> "assetbrowser.cannot_read_folder"
                else -> "more.empty"
            }
            add(Entry(tr(message), enabled = false) {})
        }
        for (script in scripts) add(Entry(script.path, icon = Glyph.SCRIPT) { toolAction("script", script.path) })
    }
}
