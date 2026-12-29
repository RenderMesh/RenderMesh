package io.github.micheanl.rendermesh.world

import io.github.micheanl.rendermesh.collision.Aabb
import io.github.micheanl.rendermesh.world.sync.*
import io.netty.buffer.Unpooled
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.resources.Identifier
import net.minecraft.world.phys.Vec3

internal fun protocolChecks() {
    val dimension = Identifier.parse("test:fixture")
    val resource = modelId("test:models/test.obj")
    val actor = ModelRecord(1L, resource, Placement(Vec3.ZERO))
    val full = checkNotNull(Change.between(null, actor))
    val packet = ModelFrame(dimension, 1, 0, 0, listOf(full))
    check(runCatching { decode(encode(packet) + byteArrayOf(1)) }.isFailure)
    check(runCatching { decode(ByteArray(ModelFrame.MAX_BYTES + 1)) }.isFailure)
    check(runCatching { packet.copy(changes = listOf(full, full)) }.isFailure)
    check(runCatching { packet.copy(changes = List(ModelFrame.MAX_CHANGES + 1) { Change.remove(it + 1L) }) }.isFailure)
    check(runCatching { Deformation(floatArrayOf(1f), IntArray(0)) }.isFailure)
    check(runCatching { Deformation(FloatArray(JOINT_VALUES) { Float.NaN }, IntArray(0)) }.isFailure)
    check(runCatching { Deformation(FloatArray(0), intArrayOf(Float.NaN.toBits(), 0, 0, 0)) }.isFailure)
    check(runCatching { Deformation(FloatArray((MAX_JOINTS + 1) * JOINT_VALUES), IntArray(0)) }.isFailure)
    val stream = FriendlyByteBuf(Unpooled.buffer())
    try {
        for (count in listOf(-1, Int.MAX_VALUE, MAX_PARTS + 1, MAX_PARTS)) {
            stream.clear()
            stream.writeVarLong(1).writeByte(16).writeDouble(0.5)
            stream.writeVarInt(count)
            check(runCatching { Change.read(stream) }.isFailure)
        }
    } finally {
        stream.release()
    }
    val largest = actor.copy(
        asset = modelId("x:" + "x".repeat(MAX_RESOURCE - 2)),
        playback = Clip("\u20ac".repeat(MAX_NAME), 0),
        motion = Motion(Vec3(1.0, 2.0, 3.0), false),
        collision = Solidity(List(MAX_PARTS) { Aabb(0.0, 0.0, 0.0, 1.0, 1.0, 1.0) }, 1.0),
        deformation = Deformation(FloatArray(MAX_JOINTS * JOINT_VALUES), IntArray(MAX_PARTICLES * PARTICLE_VALUES)),
    )
    val sender = Audience(dimension, 3L)
    val split = sender.frames(0, List(3) { largest.copy(id = it + 1L) })
    check(split.size == 3)
    val receiver = Replica(dimension)
    for (frame in split) {
        val wire = encode(frame)
        check(wire.size <= ModelFrame.MAX_BYTES && decode(wire) == frame)
        check(receiver.accept(decode(wire)))
    }
    check(receiver.ids == setOf(1L, 2L, 3L))
    val old = receiver.snapshot(1)
    val withoutBase = Change.between(actor.copy(id = 4), actor.copy(id = 4, playback = Clip("Walk", 0)))!!
    val bad = ModelFrame(dimension, 3, 3, 1, listOf(Change.remove(1L), withoutBase))
    check(runCatching { receiver.accept(bad) }.isFailure)
    check(receiver.snapshot(1) == old && receiver.tick == 0L)
    check(!receiver.accept(bad.copy(sequence = 4)))
    check(receiver.accept(sender.frames(1, emptyList()).single()))
    check(receiver.ids.isEmpty())
}
