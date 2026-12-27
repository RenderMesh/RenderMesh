package io.github.micheanl.rendermesh.preview.scene

import io.github.micheanl.rendermesh.preview.ui.tr

internal class EditorHistory(private val onCommit: (Scene) -> Unit = {}) {
    internal data class Change(val id: Long, val before: Placement?, val after: Placement?)
    internal sealed interface Step
    private class Rendering(val before: RenderOptions, val after: RenderOptions) : Step
    internal class Scene(
        val label: String,
        val changes: List<Change>,
        val before: Set<Long>,
        val after: Set<Long>,
        val originalOrder: LongArray?,
    ) : Step {
        val edit = changes.singleOrNull()?.takeIf { label.isEmpty() && it.before != null && it.after != null }
    }

    private val past = ArrayDeque<Step>()
    private val future = ArrayDeque<Step>()
    private var current: Step? = null
    private val full get() = past.size == 128
    val cursor get() = if (current != null && !full) past.size + 1 else past.size
    val size get() = if (current == null) past.size + future.size else cursor
    var dragging = false
        private set
    val canUndo get() = cursor > 0
    val canRedo get() = current == null && future.isNotEmpty()

    fun label(index: Int): String {
        if (index == 0) return tr("editorhistory.initial_state")
        val pending = current
        val step = when {
            pending != null && index == cursor -> pending
            pending != null && full -> past[index]
            index <= past.size -> past[index - 1]
            else -> future[size - index]
        }
        if (step is Rendering) {
            return tr(if (step.before.lighting != step.after.lighting) "section.environment" else "section.pipeline")
        }
        step as Scene
        if (step.label.isNotBlank()) return step.label
        val change = step.changes.first()
        val a = change.before
        val b = change.after
        val title = when {
            a == null -> tr("editorhistory.add")
            b == null -> tr("delete")
            a.name != b.name -> tr("rename")
            a.group != b.group -> tr("command.group")
            a.bones != b.bones -> tr("inspector.bones")
            a.look.model != b.look.model -> tr("editorhistory.replace_model")
            a.look != b.look || a.materials != b.materials || a.tint != b.tint || a.tintStrength != b.tintStrength ->
                tr("editorhistory.edit_material")
            a.simulation != b.simulation -> tr("section.physics")
            a.enabled != b.enabled -> if (b.enabled) tr("editorhistory.show") else tr("editorhistory.hide")
            !a.values.contentEquals(b.values) || !a.origin.contentEquals(b.origin) -> tr("section.transform")
            a.motion != b.motion || a.animation != b.animation || a.speed != b.speed -> tr("editorhistory.animation")
            else -> tr("editorhistory.edit_properties")
        }
        val name = if (step.changes.size > 1) step.changes.size.toString() else (b ?: a)?.name.orEmpty()
        return "$title  $name"
    }

    fun gesture(active: Boolean) {
        current?.let(::append)
        current = null
        dragging = active
    }

    fun configure(before: EditorSettings, after: EditorSettings, autosave: () -> Unit = {}) {
        after.validate()
        val original = before.rendering
        val next = after.rendering
        if (original == next) return
        autosave()
        record(Rendering(original, next))
    }

    private fun append(step: Step) {
        if (full) past.removeFirst()
        past.addLast(step)
        future.clear()
        if (step is Scene) onCommit(step)
    }

    fun record(step: Step) {
        if (!dragging) return append(step)
        val previous = current
        current = when {
            previous is Rendering && step is Rendering ->
                if (previous.before == step.after) null else Rendering(previous.before, step.after)
            previous is Scene && step is Scene && step.edit != null && previous.edit?.id == step.edit.id -> {
                val edit = previous.edit.copy(after = step.edit.after)
                if (edit.before.sameAs(edit.after)) null else Scene("", listOf(edit), previous.before, step.after, null)
            }
            else -> {
                previous?.let(::append)
                step
            }
        }
    }

    fun seek(target: Int, restore: (RenderOptions) -> Unit, apply: (Scene, Boolean) -> Unit): Boolean {
        gesture(false)
        if (target !in 0..size || cursor == target) return false
        val redo = cursor < target
        val source = if (redo) future else past
        val destination = if (redo) past else future
        var rendering: RenderOptions? = null
        while (cursor != target) {
            when (val step = source.last()) {
                is Scene -> apply(step, redo)
                is Rendering -> rendering = if (redo) step.after else step.before
            }
            destination.addLast(source.removeLast())
        }
        rendering?.let(restore)
        return true
    }
}

internal fun Placement?.sameAs(other: Placement?): Boolean {
    if (this == null || other == null) return this === other
    return origin.contentEquals(other.origin) && values.contentEquals(other.values) &&
        copy(origin = other.origin, values = other.values) == other
}
