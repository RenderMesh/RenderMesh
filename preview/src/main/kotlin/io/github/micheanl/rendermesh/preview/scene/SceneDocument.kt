package io.github.micheanl.rendermesh.preview.scene

import io.github.micheanl.rendermesh.preview.ui.tr
import io.github.micheanl.rendermesh.preview.viewport.ScenePreview
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import kotlinx.serialization.builtins.ListSerializer

internal fun sceneFile(file: Path) = SnapshotFile(file, ListSerializer(Placement.serializer()))

internal enum class ModelStatus { LOADING, READY, FAILED }

internal class SceneDocument(file: Path) : ScenePreview {
    private val storage = sceneFile(file)
    private var saved = LinkedHashMap<Long, Placement>()
    private var selected = emptySet<Long>()
    private var preview: SceneEdit? = null
    private var lastId = 0L
    val entries get() = preview?.values ?: saved
    val selection get() = preview?.selection ?: selected
    val primary get() = selection.lastOrNull()
    val previewing get() = preview != null
    val busy get() = storage.busy
    private var recording: SceneRecording? = null
    val recordingPath get() = recording?.path
    private fun newHistory() = EditorHistory { recording?.record(it) }
    var history = newHistory()
        private set

    fun startRecording(path: Path) {
        check(recording == null && !previewing)
        require(Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) { tr("replay.exists", path.fileName) }
        history.gesture(false)
        recording = SceneRecording(path, this)
    }

    fun recordView(view: ReplayView) {
        if (!previewing) recording?.recordView(view)
    }

    fun stopRecording(): Int {
        check(!previewing)
        history.gesture(false)
        val count = checkNotNull(recording).finish(this)
        recording = null
        return count
    }

    fun cancelRecording() {
        recording = null
    }

    private fun validate(items: List<Placement>) {
        val seen = HashSet<Long>()
        for (item in items) {
            item.validate()
            require(seen.add(item.id))
        }
    }

    fun createProject(destination: Path, copy: Boolean) {
        val output = sceneFile(destination)
        output.create(if (copy) saved.values.toList() else emptyList())
    }

    fun continueIn(next: SceneDocument) {
        next.select(selected)
        history.gesture(false)
        recording?.append(ReplayStep.Kind.SAVE, selected)
        recording?.append(ReplayStep.Kind.REOPEN, selected)
        next.recording = recording
        recording = null
    }

    fun recoverTo(destination: Path) = storage.recoverTo(destination, ::validate)

    fun load() {
        check(!busy && !previewing)
        val loaded = storage.read { items ->
            validate(items)
            if (recording != null) {
                val current = saved.values.iterator()
                require(items.size == saved.size && items.all { it.sameAs(current.next()) }) { tr("snapshot.changed") }
            }
        }
        require(loaded != null || recording == null || saved.isEmpty()) { tr("snapshot.changed") }
        history.gesture(false)
        saved = loaded.orEmpty().associateByTo(LinkedHashMap()) { it.id }
        lastId = saved.keys.maxOrNull() ?: 0L
        select(selected.filter(saved::containsKey))
        history = newHistory()
        recording?.append(ReplayStep.Kind.REOPEN, selected)
    }

    fun select(ids: Iterable<Long>) {
        check(!previewing)
        val next = ids.toCollection(LinkedHashSet())
        require(next.all(saved::containsKey))
        changeSelection(java.util.Collections.unmodifiableSet(next))
    }

    private fun changeSelection(next: Set<Long>): Boolean {
        if (selected.toList() == next.toList()) return false
        recording?.let {
            history.gesture(history.dragging)
            it.append(ReplayStep.Kind.SELECT, next)
        }
        selected = next
        return true
    }

    fun put(new: Placement?, id: Long) = transaction("") { put(id, new) }

    fun transaction(label: String, action: SceneEdit.() -> Unit): Boolean {
        check(!previewing)
        return commit(label, SceneEdit(saved, selected, lastId).apply(action))
    }

    override fun previewEdit(action: SceneEdit.() -> Unit): Boolean {
        preview = SceneEdit(saved, selected, lastId).apply(action)
        return true
    }

    fun resolveImport(label: String, status: (Placement) -> ModelStatus): ModelStatus {
        val edit = checkNotNull(preview)
        var ready = true
        for ((id, item) in edit.changes) {
            if (item == null || item.look.model.isEmpty() || item.look.model == saved[id]?.look?.model) continue
            when (status(item)) {
                ModelStatus.LOADING -> ready = false
                ModelStatus.FAILED -> {
                    finishPreview(false)
                    return ModelStatus.FAILED
                }
                ModelStatus.READY -> Unit
            }
        }
        if (!ready) return ModelStatus.LOADING
        finishPreview(true, label)
        return ModelStatus.READY
    }

    override fun finishPreview(commit: Boolean, label: String): Boolean {
        val edit = preview ?: return false
        preview = null
        return commit && this.commit(label, edit)
    }

    private fun commit(label: String, edit: SceneEdit): Boolean {
        val changes = edit.changes.mapNotNull { (id, after) ->
            val before = saved[id]
            if (before.sameAs(after)) null else EditorHistory.Change(id, before, after)
        }
        if (changes.isEmpty()) return changeSelection(edit.selection)
        val previous = selected
        selected = edit.selection
        val order = if (changes.any { it.after == null }) saved.keys.toLongArray() else null
        history.record(EditorHistory.Scene(label, changes, previous, selected, order))
        for (change in changes) write(change.id, change.after)
        lastId = edit.lastId
        storage.changed()
        return true
    }

    private fun write(id: Long, value: Placement?) {
        if (value == null) saved.remove(id) else saved[id] = value
    }

    fun seek(target: Int, restore: (RenderOptions) -> Unit = {}): Boolean {
        check(!previewing)
        return history.seek(target, restore) { step, redo ->
            for (change in step.changes) write(change.id, if (redo) change.after else change.before)
            if (!redo && step.originalOrder != null) restoreOrder(step.originalOrder)
            recording?.record(step, if (redo) ReplayStep.Kind.REDO else ReplayStep.Kind.UNDO)
            selected = if (redo) step.after else step.before
            storage.changed()
        }
    }

    fun restoreOrder(order: LongArray) {
        require(order.size == saved.size)
        val ordered = order.associateWithTo(LinkedHashMap()) { saved.getValue(it) }
        require(ordered.size == saved.size)
        saved = ordered
    }

    fun save(wait: Boolean, explicit: Boolean = wait) {
        storage.save(wait, explicit && !previewing) {
            if (wait) saved.values.toList() else saved.values.map { it.copyForEdit() }
        }
        if (explicit && !previewing) recording?.let {
            history.gesture(false)
            it.append(ReplayStep.Kind.SAVE, selected)
        }
    }
}
