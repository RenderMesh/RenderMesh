package io.github.micheanl.rendermesh.preview.scene

import io.github.micheanl.rendermesh.preview.playback.property
import io.github.micheanl.rendermesh.preview.playback.setProperty
import java.util.Collections

internal class SceneEdit(
    private val original: Map<Long, Placement>,
    selected: Iterable<Long>,
    lastId: Long,
) {
    constructor(
        entries: Collection<Placement>,
        selected: Iterable<Long> = emptyList(),
        lastId: Long = entries.maxOfOrNull { it.id } ?: 0L,
    ) : this(entries.associateBy { it.id }, selected, lastId) {
        require(original.size == entries.size)
    }

    internal val changes = linkedMapOf<Long, Placement?>()
    private var combined: Map<Long, Placement>? = null
    internal val values: Map<Long, Placement>
        get() {
            if (changes.isEmpty()) return original
            return combined ?: LinkedHashMap(original).also { result ->
                for ((id, value) in changes) {
                    if (value == null) result.remove(id) else result[id] = value
                }
                combined = result
            }
        }
    internal var lastId = lastId
        private set
    val entries: Collection<Placement> get() = values.values.map { it.copyForEdit() }
    var selection: Set<Long> = emptySet()
        private set
    val primary get() = selection.lastOrNull()

    init {
        select(selected)
    }

    private fun value(id: Long) = if (id in changes) changes[id] else original[id]

    operator fun get(id: Long) = value(id)?.copyForEdit()

    fun select(ids: Iterable<Long>) {
        val next = ids.toCollection(LinkedHashSet())
        require(next.all { value(it) != null })
        selection = Collections.unmodifiableSet(next)
    }

    internal fun put(id: Long, item: Placement?, rebase: Boolean = true) {
        if (item == null) {
            changes[id] = null
            if (id in selection) select(selection - id)
        } else {
            require(item.id == id)
            val snapshot = item.copyForEdit()
            snapshot.validate()
            if (rebase) snapshot.rebase()
            val added = value(id) == null
            changes[id] = snapshot
            lastId = maxOf(lastId, id)
            if (added) select(listOf(id))
        }
        combined = null
    }

    fun add(placement: Placement): Long {
        val id = Math.incrementExact(lastId)
        require(value(id) == null)
        put(id, placement.copy(id = id))
        return id
    }

    fun update(id: Long, action: Placement.() -> Unit) {
        put(id, requireNotNull(get(id)).apply(action))
    }

    fun updateSelected(action: Placement.() -> Unit) {
        for (id in selection) update(id, action)
    }

    fun move(dx: Double, dy: Double, dz: Double) {
        require(dx.isFinite() && dy.isFinite() && dz.isFinite())
        updateSelected {
            setProperty(0, property(0) + dx)
            setProperty(1, property(1) + dy)
            setProperty(2, property(2) + dz)
        }
    }

    fun duplicate(dx: Double = 0.0, dy: Double = 0.0, dz: Double = 0.0) {
        val copies = selection.map { add(checkNotNull(value(it))) }
        select(copies)
        if (dx != 0.0 || dy != 0.0 || dz != 0.0) move(dx, dy, dz)
    }

    fun delete() {
        val ids = selection
        selection = emptySet()
        for (id in ids) put(id, null)
    }
}
