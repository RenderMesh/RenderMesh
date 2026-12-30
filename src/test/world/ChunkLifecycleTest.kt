package io.github.micheanl.rendermesh.world

import io.github.micheanl.rendermesh.collision.Aabb
import io.github.micheanl.rendermesh.world.sync.Audience
import io.github.micheanl.rendermesh.world.sync.LevelModels
import io.github.micheanl.rendermesh.world.sync.Replica
import net.minecraft.resources.Identifier
import net.minecraft.server.level.ChunkTrackingView
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.phys.Vec3

internal fun unavailableChunks() {
    val local = Aabb(-.2, 0.0, -.2, .2, 1.0, .2)
    val absent = Fixture(null)
    val position = Vec3(0.0, 64.0, 0.0)
    LevelModels(absent) { error("Explicit shape") }.use {
        val model = it.spawn("test:models/cart.glb", position).solid(local).physics()
        repeat(20) { _ -> it.tick() }
        val state = model.snapshot()
        check(state.position == position && state.velocity == Vec3.ZERO) { "Fell through an unavailable chunk: $state" }
        check(absent.blockRequests == 0)
    }
    val body = PhysicsBody(WorldCollisions(absent), local)
    body.position.y = 64.0
    body.step(1.0)
    check(body.position.y == 64.0 && body.velocity.y == 0.0)
}

internal fun chunkLifecycleChecks() {
    val fixture = Fixture()
    val local = Aabb(-.3, 0.0, -.3, .3, 1.0, .3)
    val area = net.minecraft.world.phys.AABB(-20.0, 63.0, 0.0, 20.0, 67.0, 6.0)
    val world = Identifier.parse("test:land")
    val sender = Audience(world, 1)
    val client = Replica(world, Fixture())
    val view = ChunkTrackingView.of(ChunkPos(0, 0), 5)
    val models = LevelModels(fixture) { gateModel() }
    fun deliver() {
        sender.frames(models, view).forEach { check(client.accept(decode(encode(it)))) }
        models.finishDelivery()
    }
    val box = models.spawn("test:models/cart.glb", Vec3(-16.0, 64.0, 2.0))
        .solid(local).physics(gravity = 0.0).play("Open")
    models.tick()
    deliver()
    check(client.ids == setOf(box.id) && fixture.space.shapes(area).size == 1)
    val before = box.snapshot()
    fixture.unloaded.add(-2 to 0)
    models.chunkChanged(-2, 0, false)
    check(box.isSleeping && fixture.space.shapes(area).isEmpty())
    repeat(400) { models.tick() }
    deliver()
    check(client.ids.isEmpty() && box.snapshot().animationSeconds == before.animationSeconds)
    check(box.snapshot().position == before.position && !box.isClosed)
    fixture.unloaded.clear()
    models.chunkChanged(-2, 0, true)
    models.tick()
    deliver()
    check(!box.isSleeping && box.snapshot().animationSeconds == .1)
    check(client.snapshot(box.id) == box.snapshot())
    check(fixture.space.shapes(area).size == 1)
    box.teleport(15.1, 64.0, 2.0)
    fixture.unloaded.add(1 to 0)
    models.chunkChanged(1, 0, false)
    check(!box.isSleeping)
    box.impulse(40.0, 0.0, 0.0)
    models.tick()
    check(box.isSleeping && box.snapshot().position.x == 15.1 && box.snapshot().velocity.x == 40.0)
    box.close()
    fixture.unloaded.clear()
    models.chunkChanged(1, 0, true)
    models.tick()
    check(models.size == 0 && fixture.space.shapes(area).isEmpty())
    models.close()
    client.close()
}

internal fun chunkEdgeChecks() {
    for (chunk in -3..3) for (sign in listOf(-1, 1)) {
        val fixture = Fixture()
        val missing = chunk - sign to 0
        fixture.unloaded.add(missing)
        val x = 16.0 * chunk + if (sign > 0) .5 else 15.5
        val box = Aabb(-.5, 0.0, -.5, .5, 1.0, .5)
        LevelModels(fixture) { error("Unexpected resource load") }.use { world ->
            val actor = world.spawn("test:cube.obj", Vec3(x, 12.0, 5.0)).solid(box).physics(gravity = 0.0)
            check(!actor.isSleeping) { "Merely touching chunk $missing is not overlap" }
            actor.impulse(5.0 * sign, 0.0, 0.0)
            world.tick()
            check(!actor.isSleeping && kotlin.math.abs(actor.snapshot().position.x - x - .25 * sign) < 1e-7)
            actor.impulse(-15.0 * sign, 0.0, 0.0)
            val before = actor.snapshot()
            world.tick()
            check(actor.isSleeping && actor.snapshot().position == before.position)
            fixture.unloaded.clear()
            world.chunkChanged(missing.first, 0, true)
            world.tick()
            check(!actor.isSleeping && kotlin.math.abs(actor.snapshot().position.x - x + .25 * sign) < 1e-7)
        }
    }
}

internal fun secondarySweepChecks() {
    val fixture = Fixture()
    fixture.unloaded.add(1 to 0)
    LevelModels(fixture) { curtain() }.use { world ->
        val model = world.spawn("test:curtain.pmx", Vec3(12.0, 64.0, 8.0)).simulate()
        check(!model.isSleeping)
        val initial = model.record.deformation
        model.rigidImpulse(0, Vec3(12.0, 65.0, 8.0), Vec3(160.0, 0.0, 0.0))
        world.tick()
        check(model.isSleeping && initial == model.record.deformation) {
            "A moving rigid part can reach an unloaded chunk even when the model pivot stays still"
        }
        fixture.unloaded.clear()
        world.chunkChanged(1, 0, true)
        world.tick()
        check(!model.isSleeping && initial != model.record.deformation)
    }
}
