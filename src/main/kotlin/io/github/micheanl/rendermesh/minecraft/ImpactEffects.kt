package io.github.micheanl.rendermesh.minecraft

import kotlin.math.abs
import net.minecraft.core.particles.ParticleOptions
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.server.level.ServerLevel
import net.minecraft.sounds.SoundEvent
import net.minecraft.sounds.SoundEvents
import net.minecraft.sounds.SoundSource
import net.minecraft.world.phys.Vec3

object ImpactEffects {
    @JvmStatic
    fun sparks(impact: ModelImpact) {
        if (impact.entity.level() !is ServerLevel) return
        emit(impact, ParticleTypes.ELECTRIC_SPARK, if (impact.projectile) 8 else 4, SoundEvents.AMETHYST_BLOCK_CHIME)
    }

    @JvmStatic
    @JvmOverloads
    fun emit(
        impact: ModelImpact, particle: ParticleOptions?, count: Int, sound: SoundEvent?,
        volume: Float = 0.5f, pitch: Float = 1f,
    ) {
        val level = impact.entity.level() as? ServerLevel ?: return
        val point = impact.position
        require(point.isFinite && count >= 0) { "Invalid impact position or particle count" }
        require(volume.isFinite() && volume >= 0f && pitch.isFinite() && pitch > 0f) { "Invalid impact volume or pitch" }
        if (particle != null && count > 0) {
            level.sendParticles(particle, point.x, point.y, point.z, count, 0.04, 0.04, 0.04, 0.08)
        }
        if (sound != null && volume > 0f) {
            level.playSound(null, point.x, point.y, point.z, sound, SoundSource.BLOCKS, volume, pitch)
        }
    }

    @JvmStatic
    fun reflectedVelocity(incoming: Vec3, normal: Vec3, restitution: Double): Vec3 {
        require(incoming.isFinite && normal.isFinite && restitution in 0.0..1.0) { "Invalid impact velocity or restitution" }
        val scale = maxOf(abs(normal.x), abs(normal.y), abs(normal.z))
        require(scale > 0.0) { "Expected a nonzero impact normal" }
        val n = Vec3(normal.x / scale, normal.y / scale, normal.z / scale)
        val projection = incoming.dot(n) / n.lengthSqr()
        if (projection >= 0.0) return incoming
        val result = incoming.subtract(n.scale((1.0 + restitution) * projection))
        require(result.isFinite) { "Impact velocity overflow" }
        return result
    }
}
