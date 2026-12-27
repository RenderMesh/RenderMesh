package io.github.micheanl.rendermesh.preview.commands

import io.github.micheanl.rendermesh.preview.editor.EditorScreen
import io.github.micheanl.rendermesh.preview.scene.ModelStatus
import io.github.micheanl.rendermesh.preview.scene.SceneEdit
import io.github.micheanl.rendermesh.preview.ui.tr

internal val commands = (editSpecs + listOf(
    CommandSpec("save"), CommandSpec("reopen"), CommandSpec("copy"), CommandSpec("cut"), CommandSpec("paste"),
    CommandSpec("recover", "name [source]"),
    CommandSpec("replay", "start <name> | stop | cancel | list | watch <name> | verify <name> | play <name> [project] [step]"),
    CommandSpec("debug", "stats | wire | normals | bounds | bones | off [on | off]"),
    CommandSpec("script"), CommandSpec("macro"),
    CommandSpec("material"), CommandSpec("texture"), CommandSpec("physics"), CommandSpec("body"),
    CommandSpec("joint"), CommandSpec("cloth"),
)).associateBy { it.name }

internal val Invocation.batchEdit get() = commands[name]?.batch == true || objectEdit

internal class EditorCommands(private val editor: EditorScreen) {
    private val scene get() = editor.scene
    private class Import(val title: String, val calls: List<Invocation>)
    private var pending: Import? = null
    val importing get() = pending != null
    private var recording = ""
    private val tape = mutableListOf<Invocation>()
    val recordingName get() = recording.ifEmpty { scene.recordingName }

    private fun edits() = SceneCommands(editor.poses.frame, editor.preferences.local,
        editor::imageFile, scene::model, scene.library::modelPath) { path, kind ->
        editor.makePlacement(path, kind ?: editor.category)
    }

    fun run(line: String, acceptPreview: Boolean = false): String {
        val calls = parseCommands(line)
        require(calls.isNotEmpty()) { tr("console.empty") }
        for (call in calls) require(call.name in commands) { tr("console.unknown", call.name) }
        val single = calls.singleOrNull()
        return when {
            single?.name == "macro" -> macro(single.args)
            single?.name == "script" -> {
                val path = single.args.singleOrNull()
                require(path != null && path.endsWith(".rmcmd", true)) { tr("console.arguments", "script") }
                val file = scene.library.file(path)
                val data = java.nio.file.Files.newInputStream(file).use { it.readNBytes(65537) }
                require(data.size <= 65536) { tr("console.limit") }
                editBatch(parseCommands(data.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")))
            }
            single == null || single.batchEdit -> editBatch(calls, acceptPreview)
            else -> {
                require(recording.isEmpty()) { tr("console.recordOnly") }
                scene.autosave()
                action(single).also { scene.autosave() }
            }
        }
    }

    private fun editBatch(calls: List<Invocation>, acceptPreview: Boolean = false): String {
        require(calls.size in 1..256 && calls.all { it.batchEdit }) { tr("console.batch") }
        require(scene.canEdit || calls.all { it.name == "select" }) { tr("console.readOnly") }
        if (recording.isNotEmpty()) require(tape.size + calls.size <= 256) { tr("console.limit") }
        scene.autosave()
        val operations = edits()
        val title = calls.joinToString("; ") { it.text }.take(96)
        if (acceptPreview) {
            check(scene.previewing && calls.size == 1)
            scene.finishPreview(true, title)
        } else if (calls.all { it.name == "select" }) {
            val edit = SceneEdit(scene.entries, scene.selection)
            operations.execute(edit, calls)
            scene.select(edit.selection)
        } else if (calls.any { (it.name == "add" || it.name == "replace") && it.args.isNotEmpty() && it.args[0] != "cube" }) {
            check(scene.previewEdit { operations.execute(this, calls) })
            pending = Import(title, calls)
            return pollImport().orEmpty()
        } else scene.transaction(title) { operations.execute(this, calls) }
        return applied(title, calls)
    }

    fun cancelImport() {
        pending = null
    }

    fun pollImport(): String? {
        val task = pending ?: return null
        val status = scene.resolveImport(task.title)
        if (status == ModelStatus.LOADING) return null
        pending = null
        if (status == ModelStatus.FAILED) {
            editor.syncSelection()
            return tr("import.failed")
        }
        applied(task.title, task.calls)
        return tr("import.ready")
    }

    private fun applied(title: String, calls: List<Invocation>): String {
        if (calls.any { it.name == "replace" }) scene.resetCamera()
        editor.syncSelection()
        if (recording.isNotEmpty()) tape.addAll(calls)
        return tr("console.applied", title, scene.selection.size)
    }

    private fun macro(args: List<String>): String {
        val macros = scene.settings.macros
        val name = args.getOrNull(1).orEmpty().trim()
        fun valid(test: Boolean) = require(test) { tr("console.arguments", "macro") }
        if (args.size == 2) valid(name.length in 1..64)
        when (args.firstOrNull()) {
            "start" -> {
                valid(args.size == 2 && recordingName.isEmpty() && name !in macros)
                recording = name
                tape.clear()
                return tr("console.record", name)
            }
            "stop", "cancel" -> {
                valid(args.size == 1 && recording.isNotEmpty())
                if (args[0] == "stop") {
                    valid(tape.isNotEmpty())
                    scene.configure(scene.settings.copy(macros = macros + (recording to tape.map { it.text })))
                }
                recording = ""
                tape.clear()
            }
            "delete" -> {
                valid(args.size == 2 && name in macros)
                scene.configure(scene.settings.copy(macros = macros - name))
            }
            "play" -> {
                valid(args.size == 2 && recording.isEmpty())
                val script = requireNotNull(macros[name]) { tr("console.missing", name) }
                return editBatch(script.flatMap(::parseCommands))
            }
            else -> valid(false)
        }
        return tr("console.done", "macro")
    }

    private fun action(call: Invocation): String = with(editor) {
        val (name, args) = call
        val usage = commands.getValue(name).usage
        fun valid(test: Boolean) = require(test) { tr("console.usage", name, usage) }
        if (usage.isEmpty()) valid(args.isEmpty())
        when (name) {
            "save" -> {
                save(notify = false)
                require(!scene.saveFailed) { tr("console.saveFailed") }
            }
            "reopen" -> {
                scene.reopen()
                projectOpened()
                return tr("replay.opened", scene.projectName, scene.entries.size)
            }
            "replay" -> {
                if (args.firstOrNull() == "stop") recordView()
                val message = scene.replay(args)
                if (args.firstOrNull() == "watch") viewCamera.syncControl()
                if (args.firstOrNull() == "start") recordView()
                if (args.firstOrNull() == "play") projectOpened()
                return message
            }
            "recover" -> {
                valid(args.size in 1..2 && scene.recoverProject(args.first(), args.getOrNull(1)))
                projectOpened()
            }
            "copy", "paste", "cut" -> clipboardAction(name)
            "debug" -> return debug.set(args)
            else -> throw IllegalArgumentException(tr("console.arguments", name))
        }
        tr("console.done", name)
    }
}
