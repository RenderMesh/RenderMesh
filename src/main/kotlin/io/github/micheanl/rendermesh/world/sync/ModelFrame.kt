package io.github.micheanl.rendermesh.world.sync

import io.github.micheanl.rendermesh.collision.Aabb
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.resources.Identifier
import net.minecraft.world.phys.Vec3

private const val CREATE = 1
private const val TRANSFORM = 2
private const val PHYSICS = 4
private const val ANIMATION = 8
private const val COLLISION = 16
private const val APPEARANCE = 32
private const val DEFORMATION = 64
private const val TELEPORT = 128

@ConsistentCopyVisibility
internal data class Change private constructor(
    val id: Long, val flags: Int,
    val asset: Identifier? = null, val placement: Placement? = null, val motion: Motion? = null,
    val playback: Clip? = null, val collision: Solidity? = null, val appearance: Appearance? = null,
    val deformation: Deformation? = null,
) {
    val sizeBound get() = 224 + (asset?.toString()?.length ?: 0) * 3 + (playback?.name?.length ?: 0) * 3 +
        (collision?.boxes?.size ?: 0) * 48 + (deformation?.joints?.size ?: 0) * 4 + (deformation?.particles?.size ?: 0) * 4

    fun apply(old: ModelRecord?): ModelRecord? {
        if (flags == 0) return null
        val base = if (asset != null) null else requireNotNull(old) { "Update without spawn" }
        return ModelRecord(
            id, asset ?: checkNotNull(base).asset, placement ?: checkNotNull(base).placement,
            if (flags and PHYSICS != 0) motion else base?.motion,
            if (flags and ANIMATION != 0) playback else base?.playback,
            collision ?: base?.collision ?: Solidity.EMPTY, appearance ?: base?.appearance ?: Appearance(),
            if (flags and DEFORMATION != 0) deformation else base?.deformation,
            (base?.discontinuity ?: 0) + if (flags and TELEPORT != 0) 1 else 0,
        )
    }

    fun write(buf: FriendlyByteBuf) {
        buf.writeVarLong(id).writeByte(flags)
        if (asset != null) buf.writeUtf(asset.toString(), MAX_RESOURCE)
        placement?.let {
            buf.vector(it.position)
            buf.writeFloat(it.yaw).writeFloat(it.pitch).writeFloat(it.roll)
            buf.vector(it.scale)
        }
        if (flags and PHYSICS != 0) {
            buf.writeBoolean(motion != null)
            motion?.let {
                buf.vector(it.velocity)
                buf.writeBoolean(it.grounded)
            }
        }
        if (flags and ANIMATION != 0) {
            buf.writeBoolean(playback != null)
            playback?.let {
                buf.writeUtf(it.name, MAX_NAME).writeVarLong(it.start)
                buf.writeDouble(it.offset).writeFloat(it.speed).writeBoolean(it.loop).writeBoolean(it.paused)
            }
        }
        collision?.let {
            buf.writeDouble(it.restitution)
            buf.writeVarInt(it.boxes.size)
            for (box in it.boxes) {
                buf.writeDouble(box.minX).writeDouble(box.minY).writeDouble(box.minZ)
                buf.writeDouble(box.maxX).writeDouble(box.maxY).writeDouble(box.maxZ)
            }
        }
        appearance?.let { buf.writeBoolean(it.visible).writeInt(it.tint).writeBoolean(it.shadow) }
        if (flags and DEFORMATION != 0) {
            buf.writeBoolean(deformation != null)
            deformation?.let {
                buf.writeVarInt(it.joints.size / JOINT_VALUES)
                for (value in it.joints) buf.writeFloat(value)
                buf.writeVarInt(it.particles.size / PARTICLE_VALUES)
                for (value in it.particles) buf.writeInt(value)
            }
        }
    }

    companion object {
        fun remove(id: Long) = Change(id, 0)

        fun between(old: ModelRecord?, current: ModelRecord): Change? {
            if (old === current) return null
            val create = old == null || old.asset != current.asset
            var bits = if (create) CREATE else 0
            if (create || old.placement != current.placement) bits = bits or TRANSFORM
            if (create || old.motion != current.motion) bits = bits or PHYSICS
            if (create || old.playback != current.playback) bits = bits or ANIMATION
            if (create || old.collision != current.collision) bits = bits or COLLISION
            if (create || old.appearance != current.appearance) bits = bits or APPEARANCE
            if (create || old.deformation != current.deformation) bits = bits or DEFORMATION
            if (!create && old.discontinuity != current.discontinuity) bits = bits or TELEPORT or TRANSFORM
            if (bits == 0) return null
            return Change(
                current.id, bits, current.asset.takeIf { create }, current.placement.takeIf { bits and TRANSFORM != 0 },
                current.motion.takeIf { bits and PHYSICS != 0 }, current.playback.takeIf { bits and ANIMATION != 0 },
                current.collision.takeIf { bits and COLLISION != 0 }, current.appearance.takeIf { bits and APPEARANCE != 0 },
                current.deformation.takeIf { bits and DEFORMATION != 0 },
            )
        }

        fun read(buf: FriendlyByteBuf): Change {
            val id = buf.readVarLong()
            require(id > 0)
            val flags = buf.readUnsignedByte().toInt()
            fun has(bit: Int) = flags and bit != 0
            require(!(has(CREATE) || has(TELEPORT)) || has(TRANSFORM))
            val asset = if (has(CREATE)) modelId(buf.readUtf(MAX_RESOURCE)) else null
            val placement = if (has(TRANSFORM)) {
                Placement(buf.vector(), buf.readFloat(), buf.readFloat(), buf.readFloat(), buf.vector())
            } else null
            val motion = if (has(PHYSICS) && buf.readBoolean()) Motion(buf.vector(), buf.readBoolean()) else null
            val playback = if (has(ANIMATION) && buf.readBoolean()) {
                Clip(buf.readUtf(MAX_NAME), buf.readVarLong(), buf.readDouble(), buf.readFloat(), buf.readBoolean(), buf.readBoolean())
            } else null
            val collision = if (has(COLLISION)) {
                val bounce = buf.readDouble()
                val boxes = List(buf.count(MAX_PARTS, 48)) {
                    Aabb(buf.readDouble(), buf.readDouble(), buf.readDouble(), buf.readDouble(), buf.readDouble(), buf.readDouble())
                }
                Solidity(boxes, bounce)
            } else null
            val appearance = if (has(APPEARANCE)) Appearance(buf.readBoolean(), buf.readInt(), buf.readBoolean()) else null
            val deformation = if (has(DEFORMATION) && buf.readBoolean()) {
                val joints = FloatArray(buf.count(MAX_JOINTS, JOINT_VALUES * 4) * JOINT_VALUES) { buf.readFloat() }
                val cloth = IntArray(buf.count(MAX_PARTICLES, PARTICLE_VALUES * 4) * PARTICLE_VALUES) { buf.readInt() }
                Deformation(joints, cloth)
            } else null
            return Change(id, flags, asset, placement, motion, playback, collision, appearance, deformation)
        }
    }
}

internal data class ModelFrame(
    val dimension: Identifier,
    val epoch: Long,
    val sequence: Long,
    val tick: Long,
    val changes: List<Change>,
) : CustomPacketPayload {
    init {
        require(epoch > 0 && sequence >= 0 && tick >= 0 && changes.size <= MAX_CHANGES)
        require(dimension.toString().length <= MAX_RESOURCE)
        if (changes.size > 1) {
            val ids = LongOpenHashSet(changes.size)
            require(changes.all { ids.add(it.id) }) { "Duplicate world model update" }
        }
    }

    override fun type() = TYPE

    companion object {
        const val MAX_BYTES = 512 * 1024
        const val MAX_CHANGES = 256
        const val HEADER_BOUND = MAX_RESOURCE * 3 + 40
        val TYPE = CustomPacketPayload.Type<ModelFrame>(Identifier.fromNamespaceAndPath("rendermesh", "world_models_v1"))
        val CODEC: StreamCodec<FriendlyByteBuf, ModelFrame> = StreamCodec.of(
            { buf, packet ->
                val start = buf.writerIndex()
                buf.writeUtf(packet.dimension.toString(), MAX_RESOURCE)
                buf.writeVarLong(packet.epoch).writeVarLong(packet.sequence).writeVarLong(packet.tick)
                buf.writeVarInt(packet.changes.size)
                packet.changes.forEach { it.write(buf) }
                require(buf.writerIndex() - start <= MAX_BYTES)
            },
            { buf ->
                require(buf.readableBytes() <= MAX_BYTES)
                val dimension = Identifier.parse(buf.readUtf(MAX_RESOURCE))
                val epoch = buf.readVarLong()
                val sequence = buf.readVarLong()
                val tick = buf.readVarLong()
                val changes = List(buf.count(MAX_CHANGES, 2)) { Change.read(buf) }
                require(!buf.isReadable) { "Trailing bytes in world model update" }
                ModelFrame(dimension, epoch, sequence, tick, changes)
            },
        )
    }
}

private fun FriendlyByteBuf.vector(value: Vec3) {
    writeDouble(value.x).writeDouble(value.y).writeDouble(value.z)
}

private fun FriendlyByteBuf.vector() = Vec3(readDouble(), readDouble(), readDouble())

private fun FriendlyByteBuf.count(limit: Int, stride: Int): Int {
    val count = readVarInt()
    require(count in 0..limit && count <= readableBytes() / stride) { "Invalid model update length" }
    return count
}
