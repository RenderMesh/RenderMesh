package io.github.micheanl.rendermesh.preview.scene

import io.github.micheanl.rendermesh.preview.ui.tr
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.security.DigestOutputStream
import java.security.MessageDigest
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToStream

@Serializable
internal class SceneState(val items: List<Placement>, val selection: List<Long>) {
    constructor(scene: SceneDocument) : this(scene.entries.values.map { it.copyForEdit() }, scene.selection.toList())

    fun create(path: Path) {
        sceneFile(path).create(items)
    }
}

@Serializable
internal class ReplayStep(
    val kind: Kind,
    val selection: List<Long>,
    val label: String = "",
    val changes: Map<Long, Placement?> = emptyMap(),
    val order: LongArray? = null,
    val view: ReplayView? = null,
) {
    enum class Kind { EDIT, SELECT, UNDO, REDO, SAVE, REOPEN, VIEW }

    fun apply(scene: SceneDocument) {
        when (kind) {
            Kind.SAVE -> scene.save(true)
            Kind.REOPEN -> {
                if (scene.busy) scene.save(true)
                scene.load()
            }
            Kind.SELECT -> scene.select(selection)
            Kind.VIEW -> require(view != null && changes.isEmpty() && order == null)
            else -> {
                require(changes.isNotEmpty())
                scene.transaction(label) {
                    select(emptyList())
                    for ((id, item) in this@ReplayStep.changes) put(id, item, rebase = false)
                    select(this@ReplayStep.selection)
                }
                order?.let(scene::restoreOrder)
            }
        }
        require(scene.selection.toList() == selection)
    }
}

internal class SceneRecording(val path: Path, scene: SceneDocument) {
    private val initial = SceneState(scene)
    private val steps = mutableListOf<ReplayStep>()
    private var lastView: ReplayView? = null

    fun recordView(view: ReplayView) {
        if (lastView == view) return
        val selection = steps.lastOrNull()?.selection ?: initial.selection
        steps += ReplayStep(ReplayStep.Kind.VIEW, selection, view = view)
        lastView = view
    }

    fun append(kind: ReplayStep.Kind, selected: Set<Long>) {
        steps += ReplayStep(kind, selected.toList())
    }

    fun record(step: EditorHistory.Scene, kind: ReplayStep.Kind = ReplayStep.Kind.EDIT) {
        val undo = kind == ReplayStep.Kind.UNDO
        val changes = step.changes.associate { it.id to (if (undo) it.before else it.after)?.copyForEdit() }
        val selected = if (undo) step.before else step.after
        steps += ReplayStep(kind, selected.toList(), step.label, changes, if (undo) step.originalOrder else null)
    }

    fun finish(scene: SceneDocument): Int {
        SceneReplay.write(path, initial, steps, SceneState(scene))
        return steps.size
    }
}

@Serializable
internal class SceneReplay private constructor(
    private val version: Int,
    private val initial: SceneState,
    val steps: List<ReplayStep>,
    private val checksum: String,
) {
    inner class Player : AutoCloseable {
        private val directory = Files.createTempDirectory("rendermesh-replay")
        private val file = directory.resolve("scene.json")
        private var closed = false
        var scene: SceneDocument
            private set
        var index = 0
            private set
        var view: ReplayView? = null
            private set
        val total get() = steps.size
        val finished get() = index == total
        val current get() = steps.getOrNull(index - 1)

        init {
            try {
                scene = reset()
                if (finished) verify()
            } catch (error: Throwable) {
                close()
                throw error
            }
        }

        private fun reset(): SceneDocument {
            Files.deleteIfExists(file)
            initial.create(file)
            return SceneDocument(file).apply {
                load()
                select(initial.selection)
            }
        }

        fun advance() = seek(index + 1)

        fun seek(target: Int): Boolean {
            if (closed || target !in 0..total || target == index) return false
            if (target < index) {
                scene = reset()
                view = null
                index = 0
            }
            while (index < target) applyNext()
            if (finished) verify()
            return true
        }

        private fun applyNext() {
            val step = steps[index]
            try {
                step.apply(scene)
                if (step.kind == ReplayStep.Kind.VIEW) view = step.view
            } catch (ex: Exception) {
                throw IllegalArgumentException(tr("replay.failed", index + 1, step.label.ifEmpty { step.kind.name }), ex)
            }
            index++
        }

        private fun verify() {
            scene.save(true)
            scene.load()
            require(checksum == digest(initial, steps, SceneState(scene))) { tr("replay.mismatch") }
        }

        override fun close() {
            if (closed) return
            closed = true
            directory.toFile().deleteRecursively()
        }
    }

    fun watch() = Player()

    fun play(destination: Path? = null, through: Int = steps.size): SceneState {
        require(through in 0..steps.size) { tr("replay.step", steps.size) }
        val state = watch().use { player ->
            player.seek(through)
            val result = SceneState(player.scene)
            player.seek(player.total)
            result
        }
        if (destination != null) state.create(destination)
        return state
    }

    companion object {
        private const val VERSION = 1
        private fun storage(path: Path) = SnapshotFile(path, serializer(), Json)

        fun read(path: Path): SceneReplay {
            val replay = requireNotNull(storage(path).read()) { tr("console.missing", path.fileName) }
            require(replay.version == VERSION) { tr("replay.version", replay.version) }
            return replay
        }

        fun write(path: Path, initial: SceneState, steps: List<ReplayStep>, final: SceneState) {
            storage(path).create(SceneReplay(VERSION, initial, steps, digest(initial, steps, final)))
        }

        @OptIn(ExperimentalSerializationApi::class)
        private fun digest(initial: SceneState, steps: List<ReplayStep>, final: SceneState): String {
            val digest = MessageDigest.getInstance("SHA-256")
            DigestOutputStream(OutputStream.nullOutputStream(), digest).buffered().use {
                Json.encodeToStream(serializer(), SceneReplay(VERSION, initial, steps, ""), it)
                Json.encodeToStream(SceneState.serializer(), final, it)
            }
            return digest.digest().toHexString()
        }
    }
}
