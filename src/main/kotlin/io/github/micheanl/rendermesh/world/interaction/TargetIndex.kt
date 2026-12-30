package io.github.micheanl.rendermesh.world.interaction

import io.github.micheanl.rendermesh.collision.Aabb
import io.github.micheanl.rendermesh.collision.SpatialIndex
import io.github.micheanl.rendermesh.ffm.WorldBuffers
import io.github.micheanl.rendermesh.ffm.WorldKernel
import io.github.micheanl.rendermesh.world.ModelAction
import io.github.micheanl.rendermesh.world.ModelTarget
import io.github.micheanl.rendermesh.world.sync.ModelRecord
import java.nio.ByteBuffer
import net.minecraft.world.entity.player.Player
import net.minecraft.world.entity.projectile.ProjectileUtil
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3

internal class TargetIndex {
    private var spatial = SpatialIndex<Long>()
    private val entries = mutableMapOf<Long, ModelRecord>()
    private val candidates = ArrayList<Long>()
    private var interactive = 0

    fun clear() {
        spatial = SpatialIndex()
        entries.clear()
        interactive = 0
    }

    fun update(id: Long, state: ModelRecord?) {
        val previous = entries[id]
        if (previous != null && previous.targets != Targets.EMPTY) --interactive
        if (state == null || state.collision.boxes.isEmpty() && state.targets == Targets.EMPTY) {
            if (entries.remove(id) != null) spatial.remove(id)
            return
        }
        entries[id] = state
        if (state.targets != Targets.EMPTY) ++interactive
        val p = state.placement.position
        if (previous != null && previous.placement.position == p && previous.targets == state.targets &&
            previous.collision == state.collision) return
        var area = state.collision.boxes.reduceOrNull(Aabb::union)
        for (zone in state.targets.zones) area = area?.union(zone.box) ?: zone.box
        if (area != null) spatial.update(id, area.moved(p.x, p.y, p.z))
    }

    fun pick(player: Player, action: ModelAction): ModelTarget? {
        if (interactive == 0 || !player.isAlive || player.isSpectator || !player.canInteractWithLevel()) return null
        val reach = if (action == ModelAction.ATTACK) player.entityInteractionRange() else player.blockInteractionRange()
        val eye = player.eyePosition
        val direction = player.getViewVector(1f).normalize()
        val target = cast(eye, direction, reach, action) ?: return null
        val block = player.pick(reach, 1f, false)
        if (block.type != HitResult.Type.MISS && block.location.distanceTo(eye) <= target.distance) return null
        val swept = player.boundingBox.expandTowards(direction.scale(target.distance)).inflate(1.0)
        val entity = ProjectileUtil.getEntityHitResult(player, eye, target.point, swept,
            { !it.isSpectator && it.isPickable }, target.distance * target.distance)
        return target.takeIf { entity == null }
    }

    fun cast(eye: Vec3, direction: Vec3, reach: Double, action: ModelAction): ModelTarget? {
        if (interactive == 0 || !eye.isFinite || !direction.isFinite || !reach.isFinite() || reach <= 0) return null
        val dir = direction.normalize()
        if (dir.lengthSqr() < .99) return null
        val end = eye.add(dir.scale(reach))
        val sweep = Aabb(minOf(eye.x, end.x), minOf(eye.y, end.y), minOf(eye.z, end.z),
            maxOf(eye.x, end.x), maxOf(eye.y, end.y), maxOf(eye.z, end.z))
        candidates.clear()
        spatial.collect(sweep.inflate(1e-7), candidates)
        var count = 0
        for (id in candidates) {
            val state = entries.getValue(id)
            count += state.collision.boxes.size + state.targets.zones.size
            if (count > MAX_REGIONS) return null
        }
        if (count == 0) return null
        val buffers = WorldBuffers.current()
        val regions = buffers.buffer(0, count * 64)
        for (id in candidates) {
            val state = entries.getValue(id)
            val p = state.placement.position
            val visible = state.appearance.visible
            for (box in state.collision.boxes) regions.region(id, 0, if (visible) state.targets.mask else 0, box, p)
            state.targets.zones.forEachIndexed { i, zone ->
                regions.region(id, i + 1, if (visible) zone.mask else 0, zone.box, p)
            }
        }
        val query = buffers.buffer(2, 64).putDouble(eye.x).putDouble(eye.y).putDouble(eye.z)
            .putDouble(dir.x).putDouble(dir.y).putDouble(dir.z).putDouble(reach).putLong(action.mask.toLong())
        val out = picker(regions, null, query, buffers.buffer(3, 24))
        if (!out.hasRemaining()) return null
        val id = out.long
        val index = out.int
        val normal = normals[out.int]
        val distance = out.double
        val point = eye.add(dir.scale(distance))
        val model = entries.getValue(id)
        val p = model.placement.position
        val zone = if (index == 0) null else model.targets.zones[index - 1]
        val box = zone?.box ?: run {
            val r = point.subtract(p)
            val touch = Aabb(r.x, r.y, r.z, r.x, r.y, r.z).inflate(1e-7)
            model.collision.boxes.firstOrNull { it.overlaps(touch) } ?: return null
        }
        return ModelTarget(id, zone?.name?.ifEmpty { null }, point, normal, distance, box.moved(p.x, p.y, p.z))
    }

    private fun ByteBuffer.region(id: Long, part: Int, mask: Int, box: Aabb, p: Vec3) {
        putLong(id).putInt(part).putInt(mask)
        putDouble(p.x + box.minX).putDouble(p.y + box.minY).putDouble(p.z + box.minZ)
        putDouble(p.x + box.maxX).putDouble(p.y + box.maxY).putDouble(p.z + box.maxZ)
    }

    private companion object {
        const val MAX_REGIONS = 65_536
        val picker = WorldKernel("world_pick")
        val normals = arrayOf(Vec3(-1.0, 0.0, 0.0), Vec3(1.0, 0.0, 0.0), Vec3(0.0, -1.0, 0.0),
            Vec3(0.0, 1.0, 0.0), Vec3(0.0, 0.0, -1.0), Vec3(0.0, 0.0, 1.0))
    }
}
