package io.github.micheanl.rendermesh.world.sync

import io.github.micheanl.rendermesh.collision.Aabb
import kotlin.math.floor
import net.minecraft.server.level.ChunkTrackingView

internal fun ModelRecord.trackedBy(view: ChunkTrackingView): Boolean {
    fun chunk(value: Double) = floor(value).toInt() shr 4
    val p = placement.position
    if (view.contains(chunk(p.x), chunk(p.z))) return true
    if (view !is ChunkTrackingView.Positioned) return false
    val center = view.center()
    fun visible(box: Aabb): Boolean {
        val x = center.x().coerceIn(chunk(p.x + box.minX), chunk(p.x + box.maxX))
        val z = center.z().coerceIn(chunk(p.z + box.minZ), chunk(p.z + box.maxZ))
        return view.contains(x, z)
    }
    return collision.boxes.any(::visible) || targets.zones.any { visible(it.box) }
}
