package io.github.micheanl.rendermesh.preview.ui.panels

import io.github.micheanl.rendermesh.preview.scene.Category
import io.github.micheanl.rendermesh.preview.scene.Placement
import io.github.micheanl.rendermesh.preview.ui.ScrollState
import io.github.micheanl.rendermesh.preview.viewport.SelectionOffsets
import org.joml.Vector3d

internal class SceneList {
    private class Row(val item: Placement, var distance: Double = 0.0) {
        fun compare(distance: Double, id: Long): Int {
            val order = this.distance.compareTo(distance)
            return if (order == 0) item.id.compareTo(id) else order
        }
    }

    val offsets = SelectionOffsets()
    val eye = Vector3d()
    val scroll = ScrollState()
    var scope: Category? = null
    var filter = ""
    val category get() = scope ?: Category.WORLD
    private val ordered = ArrayList<Row>()
    val rows: List<Placement> = object : AbstractList<Placement>(), RandomAccess {
        override val size get() = ordered.size
        override fun get(index: Int) = ordered[index].item
    }
    private var revision: Long? = null
    private var moved = false
    private var bound = false
    private var categoryAtSort: Category? = null
    private var searchAtSort = ""
    private var alphabetical = false
    private val sortedAt = Vector3d()
    private val names = compareBy<Row, String>(String.CASE_INSENSITIVE_ORDER) { it.item.name }

    fun reset() {
        scope = null
        filter = ""
        scroll.reset()
        ordered.clear()
        offsets.clear()
        revision = null
    }

    fun bind(ids: Set<Long>, lookup: (Long) -> Placement?) {
        if (offsets.bind(ids, lookup)) moved = true
        bound = true
    }

    fun indexOf(item: Placement): Int {
        val distance = offsets.distanceSquared(item, sortedAt)
        val index = ordered.binarySearch { row ->
            if (alphabetical) row.item.name.compareTo(item.name, ignoreCase = true)
            else row.compare(distance, item.id)
        }
        return if (ordered.getOrNull(index)?.item?.id == item.id) index else ordered.indexOfFirst { it.item.id == item.id }
    }

    fun update(entries: Collection<Placement>, version: Long, byName: Boolean, query: String = filter) {
        val filtered = scope != categoryAtSort || query != searchAtSort
        val refresh = revision != version || byName != alphabetical
        val cameraMoved = if (filtered || bound) sortedAt != eye else sortedAt.distanceSquared(eye) > .0025
        val resort = !byName && (moved || cameraMoved)
        bound = false
        if (!filtered && !refresh && !resort) return
        if (filtered) scroll.reset()
        val narrow = !refresh && (scope == categoryAtSort || categoryAtSort == null) &&
            query.contains(searchAtSort, ignoreCase = true)
        if (!narrow) {
            ordered.clear()
            for (item in entries) if (matches(item, query)) ordered.add(Row(item))
        } else if (filtered) ordered.removeIf { !matches(it.item, query) }
        if (byName && !narrow) ordered.sortWith(names)
        if (!byName && (!narrow || resort)) {
            for (row in ordered) row.distance = offsets.distanceSquared(row.item, eye)
            ordered.sortWith { a, b -> a.compare(b.distance, b.item.id) }
            sortedAt.set(eye)
        }
        revision = version
        categoryAtSort = scope
        alphabetical = byName
        searchAtSort = query
        moved = false
    }

    private fun matches(item: Placement, query: String) =
        (scope == null || item.category == scope) && (query.isEmpty() || item.name.contains(query, true) ||
            item.group.contains(query, true) || item.look.model.contains(query, true) || item.target.contains(query, true))
}
