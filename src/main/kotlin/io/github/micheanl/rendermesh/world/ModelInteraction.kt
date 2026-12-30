package io.github.micheanl.rendermesh.world

import io.github.micheanl.rendermesh.collision.Aabb
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.phys.Vec3

enum class ModelAction(internal val mask: Int) {
    USE(1), ATTACK(2), PICK(4),
}

data class ModelTarget(
    val id: Long, val part: String?, val point: Vec3, val normal: Vec3, val distance: Double, val bounds: Aabb,
)

class ModelInteraction internal constructor(
    val model: SyncedModel, val player: ServerPlayer, val action: ModelAction, val target: ModelTarget,
) {
    val part get() = target.part
    val position get() = target.point
    val normal get() = target.normal
}

fun interface InteractionListener {
    fun interact(event: ModelInteraction)
}
