package io.github.micheanl.rendermesh.world

import io.github.micheanl.rendermesh.collision.Aabb
import net.minecraft.world.phys.Vec3

@ConsistentCopyVisibility
data class WorldModelSnapshot internal constructor(
    val id: Long,
    val resource: String,
    val serverTick: Long,
    val position: Vec3,
    val yaw: Float,
    val pitch: Float,
    val roll: Float,
    val scale: Vec3,
    val visible: Boolean,
    val tint: Int,
    val castsShadow: Boolean,
    val clip: String?,
    val animationSeconds: Double,
    val looping: Boolean,
    val paused: Boolean,
    val speed: Float,
    val physical: Boolean,
    val velocity: Vec3,
    val grounded: Boolean,
    val boxes: List<Aabb>,
    val restitution: Double,
    val simulated: Boolean,
    val simulatedJoints: Int,
    val clothParticles: Int,
    val persistentId: String?,
    val resourceHash: String?,
)
