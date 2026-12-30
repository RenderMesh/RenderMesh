package io.github.micheanl.rendermesh.world.sync

import io.github.micheanl.rendermesh.collision.Aabb
import io.github.micheanl.rendermesh.world.WorldModelSnapshot
import io.github.micheanl.rendermesh.world.interaction.Targets
import net.minecraft.resources.Identifier
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4x3d

internal const val TICKS_PER_SECOND = 20.0
internal const val MAX_NAME = 256
internal const val MAX_RESOURCE = 512
internal const val MAX_PARTS = 1024
internal const val MAX_JOINTS = 2048
internal const val MAX_PARTICLES = 8192
internal const val JOINT_VALUES = 12
internal const val PARTICLE_VALUES = 4

internal fun modelId(name: String): Identifier {
    require(name.length <= MAX_RESOURCE && ':' in name) { "Use a namespaced model resource id" }
    val id = requireNotNull(Identifier.tryParse(name)) { "Invalid model resource id" }
    require(id.namespace != "." && id.namespace != "..") { "Invalid resource namespace" }
    require(id.toString() == name && id.path.split('/').none { it.isEmpty() || it == "." || it == ".." }) {
        "Invalid model resource path"
    }
    return id
}

internal data class Placement(
    val position: Vec3,
    val yaw: Float = 0f,
    val pitch: Float = 0f,
    val roll: Float = 0f,
    val scale: Vec3 = Vec3(1.0, 1.0, 1.0),
) {
    init {
        require(position.isFinite && yaw.isFinite() && pitch.isFinite() && roll.isFinite()) { "Invalid model transform" }
        require(scale.isFinite && scale.x > 0 && scale.y > 0 && scale.z > 0) { "Expected positive model scale" }
    }

    fun matrix(out: Matrix4x3d = Matrix4x3d()): Matrix4x3d =
        out.translation(position.x, position.y, position.z)
            .rotateYXZ(Math.toRadians(yaw.toDouble()), Math.toRadians(pitch.toDouble()), Math.toRadians(roll.toDouble()))
            .scale(scale.x, scale.y, scale.z)

    fun blend(next: Placement, alpha: Float): Placement {
        if (this == next || alpha >= 1f) return next
        if (alpha <= 0f) return this
        fun angle(a: Float, b: Float): Float {
            val delta = (b.toDouble() - a + 180.0).mod(360.0) - 180.0
            return (a + alpha * delta).toFloat()
        }
        return Placement(
            position.lerp(next.position, alpha.toDouble()),
            angle(yaw, next.yaw), angle(pitch, next.pitch), angle(roll, next.roll),
            scale.lerp(next.scale, alpha.toDouble()),
        )
    }
}

internal data class Clip(
    val name: String,
    val start: Long,
    val offset: Double = 0.0,
    val speed: Float = 1f,
    val loop: Boolean = true,
    val paused: Boolean = false,
) {
    init {
        require(name.isNotBlank() && name.length <= MAX_NAME && start >= 0) { "Invalid animation name or start tick" }
        require(offset.isFinite() && offset >= 0 && offset <= Float.MAX_VALUE) { "Invalid animation offset" }
        require(speed.isFinite() && speed > 0f) { "Expected positive playback speed" }
    }

    fun time(tick: Double): Double = if (paused) offset else
        offset + (tick - start).coerceAtLeast(0.0) * speed / TICKS_PER_SECOND
}

internal data class Appearance(val visible: Boolean = true, val tint: Int = 0xffffff, val shadow: Boolean = true) {
    init {
        require(tint in 0..0xffffff) { "Expected a 24-bit RGB tint" }
    }
}

internal data class Motion(val velocity: Vec3, val grounded: Boolean) {
    init {
        require(velocity.isFinite) { "Invalid synchronized velocity" }
    }
}

internal data class Solidity(val boxes: List<Aabb>, val restitution: Double) {
    init {
        require(restitution in 0.0..1.0 && boxes.size <= MAX_PARTS) { "Invalid collision configuration" }
        require(boxes.all { it.width >= 1e-7 && it.height >= 1e-7 && it.depth >= 1e-7 }) {
            "Solid boxes require positive volume"
        }
    }

    fun at(position: Vec3) = boxes.map { it.moved(position.x, position.y, position.z) }

    companion object {
        val EMPTY = Solidity(emptyList(), 0.0)
    }
}

internal class Deformation(val joints: FloatArray, val particles: IntArray) {
    init {
        require(joints.size % JOINT_VALUES == 0 && joints.size / JOINT_VALUES <= MAX_JOINTS)
        require(particles.size % PARTICLE_VALUES == 0 && particles.size / PARTICLE_VALUES <= MAX_PARTICLES)
        require(joints.all { it.isFinite() })
        require(particles.indices.all { it % PARTICLE_VALUES == 3 || Float.fromBits(particles[it]).isFinite() })
    }

    val length get() = (joints.size + particles.size) * 4

    override fun equals(other: Any?): Boolean = this === other || other is Deformation &&
        joints.contentEquals(other.joints) && particles.contentEquals(other.particles)

    override fun hashCode(): Int = 31 * joints.contentHashCode() + particles.contentHashCode()
}

internal data class Identity(val persistentId: String? = null, val fingerprint: String? = null) {
    init {
        persistentId?.let(::modelId)
        if (fingerprint != null) require(fingerprint.length == 64 && fingerprint.all { it in '0'..'9' || it in 'a'..'f' })
    }

    companion object {
        val NONE = Identity()
    }
}

internal data class ModelRecord(
    val id: Long,
    val asset: Identifier,
    val placement: Placement,
    val motion: Motion? = null,
    val playback: Clip? = null,
    val collision: Solidity = Solidity.EMPTY,
    val appearance: Appearance = Appearance(),
    val deformation: Deformation? = null,
    val discontinuity: Long = 0,
    val targets: Targets = Targets.EMPTY,
    val identity: Identity = Identity.NONE,
) {
    init {
        require(id > 0)
    }

    fun snapshot(tick: Long) = WorldModelSnapshot(
        id, asset.toString(), tick, placement.position, placement.yaw, placement.pitch, placement.roll, placement.scale,
        appearance.visible, appearance.tint, appearance.shadow, playback?.name, playback?.time(tick.toDouble()) ?: 0.0,
        playback?.loop == true, playback?.paused == true, playback?.speed ?: 0f,
        motion != null, motion?.velocity ?: Vec3.ZERO, motion?.grounded == true,
        java.util.List.copyOf(collision.at(placement.position)), collision.restitution,
        deformation != null, (deformation?.joints?.size ?: 0) / JOINT_VALUES,
        (deformation?.particles?.size ?: 0) / PARTICLE_VALUES, identity.persistentId, identity.fingerprint,
    )
}
