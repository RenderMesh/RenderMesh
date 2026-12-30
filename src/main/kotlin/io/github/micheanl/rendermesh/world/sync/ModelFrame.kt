package io.github.micheanl.rendermesh.world.sync

import io.github.micheanl.rendermesh.collision.Aabb
import io.github.micheanl.rendermesh.world.interaction.MAX_PART_NAME
import io.github.micheanl.rendermesh.world.interaction.MAX_ZONES
import io.github.micheanl.rendermesh.world.interaction.Targets
import io.github.micheanl.rendermesh.world.interaction.Zone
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
private const val TARGETS = 256
private const val IDENTITY = 512

@ConsistentCopyVisibility
internal data class Change private constructor(
    val id: Long, val flags: Int,
    val asset: Identifier? = null, val placement: Placement? = null, val motion: Motion? = null,
    val playback: Clip? = null, val collision: Solidity? = null, val appearance: Appearance? = null,
    val deformation: Deformation? = null, val delta: PoseDelta? = null, val targets: Targets? = null,
    val identity: Identity? = null,
) {
    val sizeBound get() = 304 + (identity?.persistentId?.length ?: 0) * 3 + (targets?.sizeBound ?: 0) + (asset?.toString()?.length ?: 0) * 3 + (playback?.name?.length ?: 0) * 3 +
        (collision?.boxes?.size ?: 0) * 48 + (deformation?.length ?: delta?.expanded ?: 0)

    fun apply(old: ModelRecord?): ModelRecord? {
        if (flags == 0) return null
        val base = if (asset != null) null else requireNotNull(old) { "Update without spawn" }
        return ModelRecord(
            id, asset ?: checkNotNull(base).asset, placement ?: checkNotNull(base).placement,
            if (flags and PHYSICS != 0) motion else base?.motion,
            if (flags and ANIMATION != 0) playback else base?.playback,
            collision ?: base?.collision ?: Solidity.EMPTY, appearance ?: base?.appearance ?: Appearance(),
            if (delta != null) delta.apply(requireNotNull(base?.deformation))
            else if (flags and DEFORMATION != 0) deformation else base?.deformation,
            (base?.discontinuity ?: 0) + if (flags and TELEPORT != 0) 1 else 0,
            targets ?: base?.targets ?: Targets.EMPTY, identity ?: base?.identity ?: Identity.NONE,
        )
    }

    fun write(buf: FriendlyByteBuf) {
        buf.writeVarLong(id).writeVarInt(flags)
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
        identity?.let {
            buf.writeUtf(it.persistentId.orEmpty(), MAX_RESOURCE)
            buf.writeUtf(it.fingerprint.orEmpty(), 64)
        }
        targets?.let {
            buf.writeByte(it.mask)
            buf.writeVarInt(it.zones.size)
            for (zone in it.zones) {
                buf.writeUtf(zone.name, MAX_PART_NAME)
                buf.writeByte(zone.mask)
                val box = zone.box
                buf.writeDouble(box.minX).writeDouble(box.minY).writeDouble(box.minZ)
                buf.writeDouble(box.maxX).writeDouble(box.maxY).writeDouble(box.maxZ)
            }
        }
        if (flags and DEFORMATION != 0) {
            buf.writeByte(when {
                delta != null -> 2
                deformation != null -> 1
                else -> 0
            })
            delta?.write(buf)
            deformation?.let { PoseDelta.writeFull(buf, it) }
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
            val base = old.takeUnless { create }
            if ((base?.targets ?: Targets.EMPTY) != current.targets) bits = bits or TARGETS
            if ((base?.identity ?: Identity.NONE) != current.identity) bits = bits or IDENTITY
            if (bits == 0) return null
            val next = current.deformation.takeIf { bits and DEFORMATION != 0 }
            val patch = if (!create && old.deformation != null && next != null) {
                PoseDelta.between(old.deformation, next)
            } else null
            return Change(
                current.id, bits, current.asset.takeIf { create }, current.placement.takeIf { bits and TRANSFORM != 0 },
                current.motion.takeIf { bits and PHYSICS != 0 }, current.playback.takeIf { bits and ANIMATION != 0 },
                current.collision.takeIf { bits and COLLISION != 0 }, current.appearance.takeIf { bits and APPEARANCE != 0 },
                next.takeIf { patch == null }, patch, current.targets.takeIf { bits and TARGETS != 0 },
                current.identity.takeIf { bits and IDENTITY != 0 },
            )
        }

        fun read(buf: FriendlyByteBuf): Change {
            val id = buf.readVarLong()
            require(id > 0)
            val flags = buf.readVarInt()
            require(flags in 0..1023)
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
            val identity = if (has(IDENTITY)) {
                Identity(buf.readUtf(MAX_RESOURCE).ifEmpty { null }, buf.readUtf(64).ifEmpty { null })
            } else null
            val targets = if (has(TARGETS)) {
                val mask = buf.readUnsignedByte().toInt()
                Targets(mask, List(buf.count(MAX_ZONES, 50)) {
                    Zone(buf.readUtf(MAX_PART_NAME), buf.readUnsignedByte().toInt(),
                        Aabb(buf.readDouble(), buf.readDouble(), buf.readDouble(), buf.readDouble(), buf.readDouble(), buf.readDouble()))
                })
            } else null
            val mode = if (has(DEFORMATION)) buf.readUnsignedByte().toInt() else 0
            require(mode in 0..2 && !(has(CREATE) && mode == 2))
            val delta = if (mode == 2) PoseDelta.read(buf) else null
            val deformation = if (mode == 1) PoseDelta.readFull(buf) else null
            return Change(id, flags, asset, placement, motion, playback, collision, appearance, deformation, delta, targets, identity)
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
        require(changes.sumOf { it.delta?.expanded ?: 0 } <= MAX_BYTES)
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
        val TYPE = CustomPacketPayload.Type<ModelFrame>(Identifier.fromNamespaceAndPath("rendermesh", "world_models_v2"))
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

internal fun FriendlyByteBuf.vector(value: Vec3) {
    writeDouble(value.x).writeDouble(value.y).writeDouble(value.z)
}

internal fun FriendlyByteBuf.vector() = Vec3(readDouble(), readDouble(), readDouble())

private fun FriendlyByteBuf.count(limit: Int, stride: Int): Int {
    val count = readVarInt()
    require(count in 0..limit && count <= readableBytes() / stride) { "Invalid model update length" }
    return count
}
