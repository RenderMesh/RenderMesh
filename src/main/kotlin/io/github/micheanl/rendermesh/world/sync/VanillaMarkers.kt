package io.github.micheanl.rendermesh.world.sync

import io.github.micheanl.rendermesh.collision.Aabb
import io.github.micheanl.rendermesh.mixins.level.BlockDisplayAccess
import io.github.micheanl.rendermesh.mixins.level.DisplayAccess
import java.util.UUID
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket
import net.minecraft.network.protocol.game.ClientboundTeleportEntityPacket
import net.minecraft.network.syncher.SynchedEntityData.DataValue
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.EntityTypes
import net.minecraft.world.entity.PositionMoveRotation
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.Vec3
import org.joml.Vector3f

internal class VanillaMarkers(private val player: ServerPlayer) : AutoCloseable {
    private class Marker(val id: Int, var box: Aabb)
    private val boxes = mutableMapOf<Long, MutableList<Marker>>()
    private val audience = Audience(player.level().dimension().identifier(), 1)

    fun update(models: LevelModels) {
        for (frame in audience.frames(models, player.chunkTrackingView)) {
            for (change in frame.changes) {
                val actor = audience.record(change.id)
                val parts = actor?.proxyBoxes().orEmpty()
                val markers = boxes[change.id] ?: if (parts.isEmpty()) continue else ArrayList()
                while (markers.size > parts.size) remove(markers.removeLast())
                for ((index, box) in parts.withIndex()) {
                    if (index == markers.size) markers.add(spawn(box))
                    else move(markers[index], box)
                }
                if (markers.isEmpty()) boxes.remove(change.id) else boxes[change.id] = markers
            }
        }
    }

    private fun spawn(box: Aabb): Marker {
        val id = player.level().nextEntityId
        player.connection.send(ClientboundAddEntityPacket(id, UUID.randomUUID(), box.minX, box.minY, box.minZ,
            0f, 0f, EntityTypes.BLOCK_DISPLAY, 0, Vec3.ZERO, 0.0))
        size(id, box)
        return Marker(id, box)
    }

    private fun move(marker: Marker, box: Aabb) {
        val last = marker.box
        if (last == box) return
        if (last.width != box.width || last.height != box.height || last.depth != box.depth) size(marker.id, box)
        if (last.minX != box.minX || last.minY != box.minY || last.minZ != box.minZ) {
            val position = PositionMoveRotation(Vec3(box.minX, box.minY, box.minZ), Vec3.ZERO, 0f, 0f)
            player.connection.send(ClientboundTeleportEntityPacket.teleport(marker.id, position, emptySet(), false))
        }
        marker.box = box
    }

    private fun size(id: Int, box: Aabb) {
        val scale = Vector3f(box.width.toFloat(), box.height.toFloat(), box.depth.toFloat())
        player.connection.send(ClientboundSetEntityDataPacket(id, listOf(
            DataValue.create(BlockDisplayAccess.rendermeshState(), Blocks.STAINED_GLASS.orange().defaultBlockState()),
            DataValue.create(DisplayAccess.rendermeshScale(), scale),
            DataValue.create(DisplayAccess.rendermeshRange(), 16f),
        )))
    }

    private fun remove(marker: Marker) {
        player.connection.send(ClientboundRemoveEntitiesPacket(marker.id))
    }

    override fun close() {
        for (markers in boxes.values) markers.forEach(::remove)
        boxes.clear()
    }
}
