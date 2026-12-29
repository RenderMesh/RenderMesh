package io.github.micheanl.rendermesh.world

import io.github.micheanl.rendermesh.collision.Aabb
import io.github.micheanl.rendermesh.world.sync.*
import io.netty.buffer.Unpooled
import kotlin.random.Random
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.resources.Identifier
import net.minecraft.server.level.ChunkTrackingView
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3

private val overworld = Identifier.parse("minecraft:overworld")
private val nether = Identifier.parse("minecraft:the_nether")
private val asset = Identifier.parse("example:models/crate.glb")

internal fun encode(frame: ModelFrame): ByteArray {
    val buffer = FriendlyByteBuf(Unpooled.buffer())
    try {
        ModelFrame.CODEC.encode(buffer, frame)
        return ByteArray(buffer.readableBytes()).also { buffer.readBytes(it) }
    } finally {
        buffer.release()
    }
}

internal fun decode(bytes: ByteArray): ModelFrame {
    val buffer = FriendlyByteBuf(Unpooled.wrappedBuffer(bytes))
    try {
        return ModelFrame.CODEC.decode(buffer)
    } finally {
        buffer.release()
    }
}

internal fun replicationChecks() {
    val alice = Replica(overworld)
    val bob = Replica(overworld)
    val a = Audience(overworld, 1)
    val b = Audience(overworld, 2)
    val bounds = Aabb(-.5, 0.0, -.5, .5, 1.0, .5)
    val start = ModelRecord(1L, asset, Placement(Vec3(10.0, 64.0, 20.0)),
        collision = Solidity(listOf(bounds), .75), playback = Clip("Roll", 0L))
    val first = a.frames(1, listOf(start)).single()
    check(decode(encode(first)) == first)
    check(alice.accept(first))
    check(!alice.accept(first))
    check(!Replica(nether).accept(first))
    check(alice.snapshot(1)?.boxes == listOf(bounds.moved(10.0, 64.0, 20.0)))
    val next = start.copy(placement = Placement(Vec3(11.0, 65.0, 22.0)),
        motion = Motion(Vec3(1.0, 0.0, 2.0), false))
    val delta = a.frames(2, listOf(next)).single()
    check(encode(delta).size < encode(b.frames(2, listOf(next)).single()).size)
    check(alice.accept(decode(encode(delta))))
    check(alice.snapshot(1)?.position == next.placement.position)
    check(alice.renderTransform(1, .5f)?.position == Vec3(10.5, 64.5, 21.0))
    check(alice.snapshot(1)?.boxes?.single()?.minX == 10.5)
    for (tick in 3L..100L) {
        val clock = a.frames(tick, listOf(next)).single()
        check(clock.changes.isEmpty())
        check(alice.accept(decode(encode(clock))))
    }
    check(alice.snapshot(1)?.animationSeconds == 5.0)
    val late = Audience(overworld, 3)
    check(bob.accept(decode(encode(late.frames(100, listOf(next)).single()))))
    check(alice.snapshot(1) == bob.snapshot(1))
    val paused = next.copy(playback = Clip("Roll", 100L, 5.0, paused = true))
    alice.accept(a.frames(101, listOf(paused)).single())
    check(a.frames(102, listOf(paused)).isEmpty())
    check(alice.snapshot(1)?.animationSeconds == 5.0)
    val removed = a.frames(103, emptyList()).single()
    check(alice.accept(removed) && alice.snapshot(1) == null)
    check(!alice.accept(delta) && !alice.accept(first))
    val back = a.frames(104, listOf(next)).single()
    check(alice.accept(back))
    check(alice.snapshot(1)?.resource == asset.toString())
    check(alice.accept(Audience(overworld, 4).frames(105, emptyList()).single()))
    check(alice.snapshot(1) == null && !alice.accept(back))
    val bytes = encode(first)
    for (i in bytes.indices) {
        check(runCatching { decode(bytes.copyOf(i)) }.isFailure)
    }
    replicationOracle()
    trackingChecks()
    mirrorChecks()
    incrementalChecks()
}

private fun replicationOracle() {
    val random = Random(8353)
    val actors = (1L..450L).associateWith { ModelRecord(it, asset, Placement(Vec3(it.toDouble(), 0.0, 0.0))) }.toMutableMap()
    val listeners = List(3) { Audience(overworld, it + 1L) to Replica(overworld) }
    for (tick in 1L..90L) {
        repeat(14) {
            val id = random.nextLong(1, 451)
            val previous = actors.getValue(id)
            actors[id] = previous.copy(
                placement = Placement(Vec3(random.nextDouble(-100.0, 100.0), tick.toDouble(), 0.0)),
                playback = if (random.nextBoolean()) Clip("walk", tick) else null,
                collision = if (random.nextBoolean()) Solidity(listOf(Aabb(0.0, 0.0, 0.0, 1.0, 1.0, 1.0)), .25) else Solidity.EMPTY,
            )
        }
        listeners.forEachIndexed { index, (sender, receiver) ->
            val expected = actors.values.filter { (it.id + tick) % (index + 4) != 0L }
            val outgoing = sender.frames(tick, expected)
            for (frame in outgoing) {
                val wire = encode(frame)
                check(wire.size <= ModelFrame.MAX_BYTES)
                check(receiver.accept(decode(wire)))
                check(!receiver.accept(frame))
            }
            check(receiver.ids == expected.mapTo(mutableSetOf()) { it.id })
            for (state in expected) {
                val copy = checkNotNull(receiver.snapshot(state.id))
                check(copy.position == state.placement.position)
                check(copy.boxes == state.collision.boxes.map { box ->
                    box.moved(copy.position.x, copy.position.y, copy.position.z)
                })
                check(copy.clip == state.playback?.name)
                if (copy.clip != null) check(copy.animationSeconds == (tick - state.playback!!.start) / 20.0)
            }
        }
    }
}

private fun trackingChecks() {
    val random = Random(878)
    val origin = ChunkPos(-3, 2)
    val view = ChunkTrackingView.of(origin, 3)
    val chunks = mutableListOf<ChunkPos>()
    view.forEach { chunks.add(it) }
    repeat(1200) { index ->
        val pos = Vec3(random.nextInt(-190, 100).toDouble(), 80.0, random.nextInt(-100, 200).toDouble())
        val w = random.nextInt(1, 65).toDouble()
        val shape = Aabb(-w, 0.0, -w, w, 1.0, w)
        val state = ModelRecord(index + 1L, asset, Placement(pos), collision = Solidity(listOf(shape), 0.0))
        val expected = chunks.any { chunk ->
            val x = chunk.x() * 16
            val z = chunk.z() * 16
            pos.x + w >= x && pos.x - w < x + 16 && pos.z + w >= z && pos.z - w < z + 16
        }
        check(state.trackedBy(view) == expected) { "Tracking mismatch at $pos and radius $w" }
        check(!state.trackedBy(ChunkTrackingView.EMPTY))
    }
}

private fun mirrorChecks() {
    val area = AABB(-1.0, -1.0, -1.0, 30.0, 100.0, 30.0)
    val client = Fixture()
    val view = Replica(overworld, client)
    val sender = Audience(overworld, 3)
    val actor = ModelRecord(1, asset, Placement(Vec3(5.0, 64.0, 5.0), yaw = 350f),
        collision = Solidity(listOf(Aabb(-.25, 0.0, -.25, .25, 1.0, .25)), .5))
    val spawn = sender.frames(0, listOf(actor)).single()
    check(view.accept(decode(encode(spawn))))
    check(client.space.shapes(area).single().bounds().minX == 4.75)
    val moved = actor.copy(placement = actor.placement.copy(position = Vec3(9.0, 64.0, 5.0), yaw = 10f))
    val step = sender.frames(1, listOf(moved)).single()
    check(view.accept(decode(encode(step))))
    check(client.space.shapes(area).single().bounds().minX == 8.75)
    check(view.renderTransform(1, .5f)?.let { it.position.x == 7.0 && it.yaw == 360f } == true)
    check(view.renderTransform(1, 1f) == moved.placement)
    val teleport = actor.copy(discontinuity = 1)
    check(view.accept(sender.frames(2, listOf(teleport)).single()))
    check(view.renderTransform(1, 0f) == actor.placement)
    check(client.space.shapes(area).single().bounds().minX == 4.75)
    check(view.accept(sender.frames(3, listOf(teleport.copy(collision = Solidity.EMPTY))).single()))
    check(client.space.shapes(area).isEmpty())
    check(view.accept(sender.frames(4, listOf(teleport)).single()))
    check(client.space.shapes(area).size == 1)
    check(view.accept(Audience(overworld, 4).frames(0, listOf(moved)).single()))
    check(client.space.shapes(area).single().bounds().minX == 8.75)
    check(!view.accept(spawn))
    check(client.space.shapes(area).single().bounds().minX == 8.75)
    view.close()
    check(view.ids.isEmpty() && client.space.shapes(area).isEmpty())
    check(!view.accept(spawn))
    check(!Replica(overworld, client, 4).accept(spawn))
    check(client.space.shapes(area).isEmpty())
}

private fun incrementalChecks() {
    val random = Random(141592)
    val level = LevelModels(Fixture()) { error("Unexpected load") }
    val center = ChunkPos(0, 0)
    val origin = ChunkTrackingView.of(center, 4)
    val empty = ChunkTrackingView.EMPTY
    val views = listOf(origin, empty, ChunkTrackingView.of(ChunkPos(-5, 0), 3))
    val clients = List(3) { Audience(overworld, it + 1L) to Replica(overworld) }
    val actors = MutableList(350) { level.spawn(asset.toString(), Vec3(random.nextDouble(-128.0, 128.0), 0.0, 0.0)) }
    repeat(120) { step ->
        if (step % 2 == 0) {
            repeat(10) {
                val index = random.nextInt(actors.size)
                val actor = actors[index]
                when (random.nextInt(5)) {
                    0 -> {
                        actor.close()
                        actors[index] = level.spawn(asset.toString(), Vec3.ZERO)
                    }
                    1 -> actor.moveTo(random.nextDouble(-128.0, 128.0), 1.0, 2.0)
                    2 -> actor.teleport(4.0, 1.0, 4.0).rotate(random.nextFloat() * 360f)
                    3 -> actor.visible(random.nextBoolean()).tint(random.nextInt(0x1000000))
                    4 -> actor.solid(Aabb(-1.0, 0.0, -1.0, 1.0, 1.0, 1.0))
                }
            }
        }
        level.tick()
        clients.forEachIndexed { i, (sender, receiver) ->
            if (i == 2 && step % 7 == 0) return@forEachIndexed
            val view = if (i == 0) origin else views[(step / 8 + i) % views.size]
            val frames = sender.frames(level, view)
            if (step % 2 == 1 && i == 0) check(frames.isEmpty())
            frames.forEach { check(receiver.accept(decode(encode(it)))) }
            val expected = actors.filter { it.record.trackedBy(view) }
            check(expected.map { it.id }.toSet() == receiver.ids)
            for (actor in expected) {
                val actual = checkNotNull(receiver.snapshot(actor.id))
                check(actual == actor.snapshot().copy(serverTick = actual.serverTick))
            }
        }
        level.finishDelivery()
    }
    level.close()
}
