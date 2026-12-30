package io.github.micheanl.rendermesh.world

import io.github.micheanl.rendermesh.collision.Aabb
import io.github.micheanl.rendermesh.world.sync.*
import kotlin.random.Random
import net.minecraft.resources.Identifier
import net.minecraft.server.level.ChunkTrackingView
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.phys.Vec3

internal fun deltaChecks() {
    val dimension = Identifier.parse("demo:world")
    val sender = Audience(dimension, 1)
    val receiver = Replica(dimension)
    val actor = ModelRecord(1, modelId("demo:models/avatar.pmx"), Placement(Vec3.ZERO))
    var tick = 0L
    fun stream(joints: FloatArray, cloth: IntArray): Int {
        val state = actor.copy(deformation = Deformation(joints, cloth))
        val frames = sender.frames(tick++, listOf(state))
        val bytes = frames.sumOf { packet ->
            val wire = encode(packet)
            check(receiver.accept(decode(wire)))
            wire.size
        }
        check(receiver.record(1) == state)
        return bytes
    }
    val joints = FloatArray(1200) { if (it % 12 in listOf(0, 4, 8)) 1f else 0f }
    val cloth = IntArray(4000) { if (it % 4 == 3) 0 else (it * 0.001f).toBits() }
    val initial = stream(joints, cloth)
    check(stream(joints, cloth) == 0)
    val first = stream(joints, cloth.clone().also { it[0] = .02f.toBits() })
    check(first * 100 < initial) { "A single particle took $first bytes, initial state $initial" }
    val random = Random(441)
    for ((bones, count) in listOf(0 to 3, 1 to 0, 50 to 100, MAX_JOINTS to MAX_PARTICLES)) {
        var a = FloatArray(bones * JOINT_VALUES)
        var b = IntArray(count * PARTICLE_VALUES)
        stream(a, b)
        repeat(40) { pass ->
            a = a.clone()
            b = b.clone()
            val edits = if (pass % 4 == 0) a.size + b.size else random.nextInt(1, 22)
            repeat(edits) {
                val index = random.nextInt(a.size + b.size)
                if (index < a.size) a[index] = random.nextFloat()
                else b[index - a.size] = random.nextFloat().toBits()
            }
            stream(a, b)
        }
    }
    check(receiver.accept(decode(encode(sender.frames(tick, listOf(actor)).single()))))
    check(receiver.record(1) == actor)
}

internal fun syncBudgetChecks() {
    val dimension = Identifier.parse("demo:budget")
    val view = ChunkTrackingView.of(ChunkPos(0, 0), 8)
    val sender = Audience(dimension, 1)
    val receiver = Replica(dimension)
    val unlimited = Audience(dimension, 2)
    val near = Replica(dimension)
    val capped = SyncPolicy(deformationBytesPerTick = 100, fullRateDistance = 8.0, distantInterval = 3)
    val world = LevelModels(Fixture()) { curtain() }
    world.use {
        val actors = List(4) { i ->
            world.spawn("demo:models/curtain.pmx", Vec3(20.0 + i * 3, 40.0, 4.0)).simulate()
        }
        val budgetCounts = actors.associate { it.id to 0 }.toMutableMap()
        var partial = false
        repeat(50) { step ->
            world.tick()
            if (step == 5) actors[0].tint(0x123456)
            if (step == 9) actors[1].teleport(23.0, 44.0, 4.0)
            if (step == 20) actors[2].solid(Aabb(-.1, 0.0, -.1, .1, .3, .1))
            if (step == 40) actors[3].close()
            for (frame in sender.frames(world, view, Vec3.ZERO, capped)) check(receiver.accept(decode(encode(frame))))
            for (frame in unlimited.frames(world, view)) check(near.accept(decode(encode(frame))))
            for ((i, actor) in actors.withIndex()) {
                if (actor.isClosed) {
                    check(receiver.record(actor.id) == null && near.record(actor.id) == null)
                    continue
                }
                val state = checkNotNull(receiver.record(actor.id))
                check(near.record(actor.id)!!.deformation == actor.record.deformation)
                check(state.appearance == actor.record.appearance && state.collision == actor.record.collision)
                check(state.placement == actor.record.placement)
                if (state.deformation == actor.record.deformation) {
                    budgetCounts[actor.id] = budgetCounts.getValue(actor.id) + 1
                } else {
                    check(step > 0 && !(step == 9 && i == 1) && !(step >= 20 && i == 2))
                    partial = true
                }
            }
            world.finishDelivery()
        }
        check(partial && budgetCounts.values.all { it >= 3 }) { "Starved viewer $budgetCounts" }
        for (frame in sender.frames(world, view, Vec3.ZERO, SyncPolicy())) check(receiver.accept(decode(encode(frame))))
        for (actor in actors) if (!actor.isClosed) check(receiver.record(actor.id)?.deformation == actor.record.deformation)
    }
}

internal fun idleRevisionChecks() {
    val world = LevelModels(Fixture()) { gateModel() }
    val dim = Identifier.parse("demo:quiet")
    val view = ChunkTrackingView.of(ChunkPos(0, 0), 3)
    val sender = Audience(dim, 1)
    val client = Replica(dim)
    world.use {
        val model = it.spawn("demo:models/door.glb", Vec3(1.0, 2.0, 3.0))
        for (frame in sender.frames(world, view)) check(client.accept(frame))
        world.finishDelivery()
        val revision = world.round
        repeat(128) {
            world.tick()
            check(sender.frames(world, view).isEmpty())
            world.finishDelivery()
        }
        check(revision == world.round) { "An idle level advanced its change revision" }
        model.play("Open")
        world.finishDelivery()
        repeat(8) {
            world.tick()
            for (frame in sender.frames(world, view)) check(client.accept(frame))
            check(client.snapshot(model.id) == model.snapshot())
            world.finishDelivery()
        }
        model.stop()
        world.finishDelivery()
        repeat(1000) {
            world.tick()
            world.finishDelivery()
        }
        check(client.accept(sender.frames(world, view).single()))
        check(client.snapshot(model.id) == model.snapshot())
    }
}
