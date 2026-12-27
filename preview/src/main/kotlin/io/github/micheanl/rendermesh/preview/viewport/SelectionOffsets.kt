package io.github.micheanl.rendermesh.preview.viewport

import io.github.micheanl.rendermesh.preview.commands.quoteArgument
import io.github.micheanl.rendermesh.preview.playback.property
import io.github.micheanl.rendermesh.preview.scene.Category
import io.github.micheanl.rendermesh.preview.scene.Placement
import io.github.micheanl.rendermesh.preview.scene.PlacementOrigin
import org.joml.Vector3dc

internal fun renameAction(id: Long, name: String) = "select #$id; rename ${quoteArgument(name)}"

internal class SelectionOffsets {
    private val anchors = mutableMapOf<Long, PlacementOrigin>()

    fun clear() = anchors.clear()

    fun bind(ids: Set<Long>, lookup: (Long) -> Placement?): Boolean {
        var moved = false
        anchors.entries.removeIf { (id, point) ->
            if (id in ids) return@removeIf false
            if (!moved) moved = lookup(id)?.let { !point.matches(it) } ?: true
            true
        }
        for (id in ids) {
            if (id in anchors) continue
            val item = lookup(id) ?: continue
            if (item.category != Category.ITEM) {
                val point = PlacementOrigin(item.origin[0], item.origin[1], item.origin[2])
                anchors[id] = point
                if (!point.matches(item)) moved = true
            }
        }
        return moved
    }

    private fun PlacementOrigin.matches(item: Placement) = x == item.x && y == item.y && z == item.z

    fun base(item: Placement, index: Int): Double {
        if (index == 1 && item.category != Category.ITEM) item.placementOrigin?.let { return it.y }
        return anchors[item.id]?.get(index) ?: item.offsetBase(index)
    }

    fun value(item: Placement, index: Int) = item.property(index) - base(item, index)

    fun distanceSquared(item: Placement, eye: Vector3dc): Double {
        if (anchors.isEmpty()) return item.distance2(eye)
        val anchor = anchors[item.id] ?: return item.distance2(eye)
        return eye.distanceSquared(anchor.x, anchor.y, anchor.z)
    }

    fun distance(item: Placement, eye: Vector3dc) = kotlin.math.sqrt(distanceSquared(item, eye)).toInt()
}
