package io.github.micheanl.rendermesh.minecraft

import kotlin.math.abs
import kotlin.random.Random
import net.minecraft.world.phys.Vec3

fun impactEffectsChecks() {
    val incoming = Vec3(2.0, -3.0, 4.0)
    for (scale in listOf(1e-280, 1.0, 3.0, 1e280)) {
        val normal = Vec3(0.0, scale, 0.0)
        check(ImpactEffects.reflectedVelocity(incoming, normal, 0.5) == Vec3(2.0, 1.5, 4.0))
        check(ImpactEffects.reflectedVelocity(incoming, normal, 0.0) == Vec3(2.0, 0.0, 4.0))
    }
    val outward = Vec3(0.5, 1.0, 0.0)
    check(ImpactEffects.reflectedVelocity(outward, Vec3.Y_AXIS, 1.0) == outward)
    check(ImpactEffects.reflectedVelocity(Vec3.ZERO, Vec3.Y_AXIS, 1.0) == Vec3.ZERO)
    val invalid = Vec3(Double.NaN, 0.0, 0.0)
    for ((velocity, normal) in listOf(incoming to Vec3.ZERO, incoming to invalid, invalid to Vec3.Y_AXIS)) {
        check(runCatching { ImpactEffects.reflectedVelocity(velocity, normal, 0.5) }.exceptionOrNull() is IllegalArgumentException)
    }
    for (invalidFactor in listOf(Double.NaN, -0.01, 1.01)) {
        check(runCatching { ImpactEffects.reflectedVelocity(incoming, Vec3.Y_AXIS, invalidFactor) }.isFailure)
    }
    val random = Random(2728)
    repeat(1024) {
        fun component() = random.nextDouble(-10.0, 10.0)
        val v = Vec3(component(), component(), component())
        val n = Vec3(component(), component(), component()).normalize()
        val coefficient = random.nextDouble()
        val after = ImpactEffects.reflectedVelocity(v, n, coefficient)
        val expected = if (v.dot(n) < 0.0) -coefficient * v.dot(n) else v.dot(n)
        check(abs(after.dot(n) - expected) < 1e-11)
        check(after.cross(n).distanceTo(v.cross(n)) < 1e-11)
        check(after.lengthSqr() <= v.lengthSqr() + 1e-11)
    }
}
