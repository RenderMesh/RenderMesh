package io.github.micheanl.rendermesh.preview.scene

import io.github.micheanl.rendermesh.preview.commands.commands
import io.github.micheanl.rendermesh.preview.ui.tr
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

internal fun projectTitleFits(name: String) = name.length <= 96 && "$name.json.bak".toByteArray().size <= 255

internal class EditorProjects(private val world: Path) {
    private val folder = world.resolveSibling(world.fileName.toString().removeSuffix(".json") + ".projects")
    private val recordings = folder.resolve("replays")
    var document = SceneDocument(world)
        private set
    var name = ""
        private set
    val recordingName get() = document.recordingPath?.fileName?.toString()?.removeSuffix(".json").orEmpty()

    private fun path(dir: Path, name: String): Path {
        require(name.isNotBlank() && projectTitleFits(name) && name == name.trim() &&
            name.all { it.isLetterOrDigit() || it in " .-_" } && name != "." && name != "..") { tr("replay.badName", name) }
        return dir.resolve("$name.json")
    }

    private fun project(name: String) = if (name.isEmpty()) world else path(folder, name)

    private fun list(dir: Path): List<String> {
        if (!Files.isDirectory(dir, NOFOLLOW_LINKS)) return emptyList()
        return Files.list(dir).use { stream ->
            stream.filter { Files.isRegularFile(it, NOFOLLOW_LINKS) }
                .map { it.fileName.toString() }.filter { it.endsWith(".json") }.map { it.removeSuffix(".json") }.sorted().toList()
        }
    }

    fun names() = list(folder)
    fun replayNames() = list(recordings)

    fun recover(name: String, source: String?) {
        require(recordingName.isEmpty()) { tr("replay.active", recordingName) }
        (source?.let { SceneDocument(project(it)) } ?: document).recoverTo(path(folder, name))
    }

    fun open(name: String, create: Boolean = false, copy: Boolean = false) {
        require(!copy || create)
        require(recordingName.isEmpty() || copy) { tr("replay.active", recordingName) }
        check(!document.previewing)
        val target = if (create) path(folder, name) else project(name)
        if (!copy) document.save(wait = true, explicit = false)
        if (create) document.createProject(target, copy)
        else if (name.isNotEmpty()) require(Files.isRegularFile(target, NOFOLLOW_LINKS)) { tr("console.missing", name) }
        val next = SceneDocument(target)
        next.load()
        if (copy) document.continueIn(next)
        document = next
        this.name = name
    }

    fun reopen() {
        check(!document.previewing)
        document.save(wait = true, explicit = false)
        require(Files.isRegularFile(project(name), NOFOLLOW_LINKS)) { tr("console.missing", project(name).fileName) }
        document.load()
    }

    fun recording(title: String) = SceneReplay.read(path(recordings, title))

    fun replay(args: List<String>): String {
        fun valid(ok: Boolean) = require(ok) { tr("console.usage", "replay", commands.getValue("replay").usage) }
        val action = args.firstOrNull()
        val title = args.getOrNull(1).orEmpty()
        val active = recordingName
        when (action) {
            "start" -> {
                valid(args.size == 2 && active.isEmpty())
                document.startRecording(path(recordings, title))
                return tr("replay.started", title)
            }
            "stop", "cancel" -> {
                valid(args.size == 1 && active.isNotEmpty())
                if (action == "stop") return tr("replay.saved", active, document.stopRecording())
                document.cancelRecording()
                return tr("console.done", "replay cancel")
            }
            "list" -> {
                valid(args.size == 1)
                return list(recordings).joinToString(", ").ifEmpty { tr("console.empty") }
            }
            "play", "verify" -> {
                valid(if (action == "verify") args.size == 2 else args.size in 2..4 && active.isEmpty())
                val replay = recording(title)
                if (action == "verify") {
                    val state = replay.play()
                    return tr("replay.verified", title, replay.steps.size, state.items.size)
                }
                val step = args.getOrNull(3)?.let { it.toIntOrNull() ?: -1 } ?: replay.steps.size
                val target = args.getOrNull(2) ?: title
                val output = path(folder, target)
                require(Files.notExists(output, NOFOLLOW_LINKS)) { tr("replay.exists", target) }
                document.save(wait = true, explicit = false)
                val state = replay.play(output, step)
                open(target)
                document.select(state.selection)
                return tr("replay.played", target, step, replay.steps.size)
            }
            else -> throw IllegalArgumentException(tr("console.usage", "replay", commands.getValue("replay").usage))
        }
    }
}
