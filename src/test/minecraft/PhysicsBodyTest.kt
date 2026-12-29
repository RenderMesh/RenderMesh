package io.github.micheanl.rendermesh.minecraft

import io.github.micheanl.rendermesh.collision.Aabb
import kotlin.math.abs
import kotlin.math.exp
import net.minecraft.world.phys.Vec3
import net.minecraft.world.phys.shapes.Shapes
import org.joml.Vector3d

private fun near(actual: Double, expected: Double) {
    check(abs(actual - expected) < 1e-8) { "Expected $expected, got $actual" }
}

internal fun physicsBodyChecks() {
    val unit = Aabb(-0.5, 0.0, -0.5, 0.5, 1.0, 0.5)
    registrationChecks(unit)
    val free = WorldCollisions(Fixture())
    val thrown = PhysicsBody(free, unit, mass = 2.0)
    thrown.position.set(-3.0, 20.0, 1.0)
    thrown.impulse(Vector3d(6.0, 2.0, 0.0))
    val delta = thrown.step(1.375)
    near(delta.x(), 3.0 * 1.375)
    near(delta.y(), 1.375 - 9.81 * 1.375 * 1.375 / 2)
    near(thrown.position.x, -3.0 + delta.x())
    near(thrown.velocity.y, 1.0 - 9.81 * 1.375)
    check(!thrown.grounded && thrown.bounds == unit.moved(thrown.position))

    val damped = PhysicsBody(free, unit)
    damped.gravity = 0.0
    damped.drag = 2.0
    damped.velocity.set(8.0, 0.0, 0.0)
    near(damped.step(0.5).x(), 4.0 * (1.0 - exp(-1.0)))
    near(damped.velocity.x, 8.0 * exp(-1.0))

    val floor = Shapes.box(-16.0, -1.0, -16.0, 16.0, 0.0, 16.0)
    val ground = WorldCollisions(Fixture(listOf(floor)))
    val dropped = PhysicsBody(ground, unit)
    dropped.position.y = 3.0
    dropped.velocity.x = 1.0
    dropped.friction = 0.8
    dropped.step(1.0)
    check(dropped.grounded)
    near(dropped.position.y, 0.0)
    near(dropped.velocity.length(), 0.0)
    dropped.impulse(Vector3d(0.0, 4.0, 0.0))
    check(dropped.step(0.05).y() > 0.0 && !dropped.grounded)

    val bounce = PhysicsBody(ground, unit)
    bounce.gravity = 0.0
    bounce.rebound = 0.5
    bounce.friction = 0.0
    bounce.position.y = 1.0
    bounce.velocity.set(2.0, -4.0, 0.0)
    bounce.step(0.5)
    near(bounce.position.y, 0.5)
    near(bounce.velocity.y, 2.0)
    near(bounce.velocity.x, 2.0)

    val rolling = PhysicsBody(ground, unit)
    rolling.gravity = 0.0
    rolling.velocity.x = 1.0
    rolling.step(0.25)
    check(rolling.grounded) { "Horizontal travel on flat support lost ground contact" }
    rolling.position.x = 18.0
    rolling.step(0.05)
    check(!rolling.grounded)

    val settling = PhysicsBody(ground, unit)
    settling.rebound = 0.4
    settling.position.y = 0.7
    settling.step(4.0)
    check(settling.grounded && settling.velocity.y == 0.0) {
        "A damped bounce should settle: ${settling.position.y}, ${settling.velocity.y}"
    }
    near(settling.position.y, 0.0)

    val hit = PhysicsBody(free, unit, mass = 3.0)
    check(hit.impact(Vec3(1.0, 0.5, 0.0), Vec3(-1.0, 0.0, 0.0)))
    near(hit.velocity.x, 5.0)
    near(hit.velocity.y, 0.0)
    check(!hit.impact(Vec3(-1.0, 0.0, 0.0), Vec3(-1.0, 0.0, 0.0)))
    near(hit.velocity.x, 5.0)
    check(hit.step(0.0).lengthSquared() == 0.0)
    for (bad in listOf(-1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
        invalid { hit.step(bad) }
        invalid { PhysicsBody(free, unit, mass = bad) }
        invalid { hit.impact(Vec3.X_AXIS, Vec3.Y_AXIS, bad) }
    }
    invalid { PhysicsBody(free, unit, mass = 0.0) }
    invalid { hit.impulse(Vector3d(Double.NaN)) }
    val savedPosition = Vector3d(hit.position)
    val savedVelocity = Vector3d(hit.velocity)
    hit.drag = -1.0
    invalid { hit.step(0.1) }
    check(hit.position == savedPosition && hit.velocity == savedVelocity)
}

private fun registrationChecks(unit: Aabb) {
    val fixture = Fixture()
    val world = WorldCollisions(fixture)
    val handle = fixture.space.add(listOf(unit.moved(2.0, 0.0, 0.0)))
    val wall = fixture.space.add(listOf(unit.moved(4.0, 0.0, 0.0)))
    val body = PhysicsBody(world, unit, handle = handle)
    body.gravity = 0.0
    body.velocity.x = 6.0
    world.ignored = wall
    val delta = body.step(1.0)
    near(delta.x(), 3.0)
    near(body.velocity.x, 0.0)
    check(world.ignored === wall)
    check(world.boxes(body.bounds.inflate(0.1)).single() == body.bounds)
    val position = Vector3d(body.position)
    body.velocity.x = -1.0
    handle.close()
    check(runCatching { body.step(0.25) }.isFailure)
    check(body.position == position && body.velocity.x == -1.0 && world.ignored === wall)
    wall.close()
}
