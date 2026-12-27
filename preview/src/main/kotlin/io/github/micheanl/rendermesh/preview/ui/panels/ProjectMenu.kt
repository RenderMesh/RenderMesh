package io.github.micheanl.rendermesh.preview.ui.panels

import io.github.micheanl.rendermesh.preview.commands.Command
import io.github.micheanl.rendermesh.preview.commands.Invocation
import io.github.micheanl.rendermesh.preview.commands.Keymap
import io.github.micheanl.rendermesh.preview.editor.EditorScreen
import io.github.micheanl.rendermesh.preview.scene.projectTitleFits
import io.github.micheanl.rendermesh.preview.ui.Box
import io.github.micheanl.rendermesh.preview.ui.Glyph
import io.github.micheanl.rendermesh.preview.ui.Popup.Entry
import io.github.micheanl.rendermesh.preview.ui.tr

internal class ProjectTitles(names: List<String>) {
    val ordered = names.toSet()

    fun projectChoices(current: String): Pair<List<String>, Int> {
        val choices = buildList {
            add("")
            ordered.filterTo(this) { it.isNotEmpty() }
        }
        return choices to choices.indexOf(current).coerceAtLeast(0)
    }

    fun suggest(base: String): String {
        var stem = base.take(96).trimEnd()
        var suffix = ""
        var index = 1
        while (true) {
            while (!projectTitleFits(stem + suffix)) stem = stem.dropLast(1).trimEnd()
            val title = stem + suffix
            if (title !in ordered) return title
            suffix = " " + ++index
        }
    }
}

internal fun replayCopy(title: String, destination: String, step: Int?) =
    Invocation("replay", listOfNotNull("play", title, destination, step?.toString()))

private inline fun <T> EditorScreen.readMenuData(read: () -> T): T? = try {
    read()
} catch (failure: Exception) {
    scene.problem(tr("assetbrowser.cannot_read_folder"), failure)
    null
}

private fun EditorScreen.projectTitles() = ProjectTitles(readMenuData(scene::projectNames).orEmpty())

private fun EditorScreen.newTitle(prompt: String, suggestion: String, submit: (String) -> Boolean) {
    ask(prompt, suggestion) { name -> name.isNotBlank() && name == name.trim() && projectTitleFits(name) && submit(name) }
}

internal fun EditorScreen.projectMenu(at: Box) {
    val idle = scene.recordingName.isEmpty()
    menu(at, tr("project.title", scene.projectName)) {
        fun shortcut(command: Command) = Keymap.label(command, scene.settings.bindings)
        add(Entry(Command.UNDO.label, shortcut(Command.UNDO), icon = Glyph.UNDO, enabled = scene.history.canUndo) { history(false) })
        add(Entry(Command.REDO.label, shortcut(Command.REDO), icon = Glyph.REDO, enabled = scene.history.canRedo) { history(true) })
        add(Entry(tr("project.new"), icon = Glyph.NEW_FILE, enabled = idle) {
            newTitle(tr("project.name"), projectTitles().suggest(tr("project.default"))) { project(it, create = true) }
        })
        add(Entry(Command.OPEN.label, shortcut(Command.OPEN), icon = Glyph.FOLDER, enabled = idle) { openProjectMenu(at) })
        add(Entry(Command.SAVE_COPY.label, shortcut(Command.SAVE_COPY), icon = Glyph.SAVE_AS, enabled = scene.canEdit) { saveProjectAs() })
        add(Entry(tr("project.reopen"), icon = Glyph.REFRESH) { actions.submit("reopen") })
        add(Entry(tr("project.recover"), icon = Glyph.RECOVER, enabled = idle) { openProjectMenu(at, recover = true) })
        add(Entry(tr("control.replay"), icon = Glyph.REPLAY) { replayMenu(at) })
    }
}

internal fun EditorScreen.saveProjectAs() {
    if (!scene.canEdit) return actions.tell(tr("console.readOnly"))
    val title = projectTitles().suggest(tr("project.copy", scene.projectName))
    newTitle(Command.SAVE_COPY.label, title) { project(it, create = true, copy = true) }
}

internal fun EditorScreen.openProjectMenu(at: Box, recover: Boolean = false) {
    if (scene.recordingName.isNotEmpty()) return actions.tell(tr("replay.active", scene.recordingName))
    val projects = projectTitles()
    val (choices, current) = projects.projectChoices(scene.currentProject)
    menu(at, if (recover) tr("project.recover") else Command.OPEN.label, initial = current) {
        for (name in choices) {
            val label = name.ifEmpty { tr("project.world") }
            val badge = if (name == scene.currentProject) tr("nav.current") else ""
            add(Entry(label, badge, icon = if (name.isEmpty()) Glyph.WORLD else Glyph.PROJECT) {
                if (!recover) project(name) else {
                    val suggested = projects.suggest(tr("project.recovered", label))
                    newTitle(tr("project.restore"), suggested) { destination ->
                        actions.submit(Invocation("recover", listOf(destination, name)).text)
                    }
                }
            })
        }
    }
}

internal fun EditorScreen.replayMenu(at: Box) {
    val active = scene.recordingName
    val titles = ProjectTitles(readMenuData(scene::replayNames).orEmpty())
    menu(at, if (active.isEmpty()) tr("control.replay") else tr("console.record", active)) {
        if (active.isEmpty()) {
            add(Entry(tr("replay.start"), icon = Glyph.ADD, enabled = scene.canEdit) {
                newTitle(tr("replay.title"), titles.suggest(tr("replay.default"))) {
                    actions.submit(Invocation("replay", listOf("start", it)).text)
                }
            })
        } else {
            add(Entry(tr("replay.stop"), icon = Glyph.STOP) { actions.submit("replay stop") })
            add(Entry(tr("replay.discard"), icon = Glyph.DELETE) {
                menu(at) {
                    add(Entry(tr("cancel"), "Esc") {})
                    add(Entry(tr("replay.confirmDiscard", active), icon = Glyph.DELETE) { actions.submit("replay cancel") })
                }
            })
        }
        if (titles.ordered.isEmpty()) add(Entry(tr("replay.empty"), enabled = false) {})
        for (name in titles.ordered) add(Entry(name, icon = Glyph.REPLAY) { replayActions(at, name) })
    }
}

private fun EditorScreen.replayActions(at: Box, name: String) {
    val idle = scene.recordingName.isEmpty()
    fun copy(step: Int? = null) {
        val suggested = projectTitles().suggest(tr("project.copy", name))
        newTitle(tr("replay.copy"), suggested) { actions.submit(replayCopy(name, it, step).text) }
    }
    menu(at, name) {
        add(Entry(tr("replay.watch"), icon = Glyph.PLAY, enabled = idle) {
            actions.submit(Invocation("replay", listOf("watch", name)).text)
        })
        add(Entry(tr("replay.verify"), icon = Glyph.CONFIRM) {
            actions.submit(Invocation("replay", listOf("verify", name)).text)
        })
        add(Entry(tr("replay.copy"), icon = Glyph.DUPLICATE, enabled = idle) { copy() })
        add(Entry(tr("replay.partial"), icon = Glyph.HISTORY, enabled = idle) {
            val size = readMenuData { scene.replaySize(name) } ?: return@Entry
            ask(tr("replay.through", size), size.toString()) { text ->
                val step = text.toIntOrNull() ?: return@ask false
                if (step !in 0..size) return@ask false
                copy(step)
                true
            }
        })
    }
}
