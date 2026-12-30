package io.github.micheanl.rendermesh.world.storage

import io.github.micheanl.rendermesh.collision.Aabb
import io.github.micheanl.rendermesh.ffm.WorldBuffers
import io.github.micheanl.rendermesh.ffm.WorldKernel
import io.github.micheanl.rendermesh.world.interaction.MAX_PART_NAME
import io.github.micheanl.rendermesh.world.interaction.MAX_ZONES
import io.github.micheanl.rendermesh.world.sync.Appearance
import io.github.micheanl.rendermesh.world.sync.Clip
import io.github.micheanl.rendermesh.world.sync.MAX_NAME
import io.github.micheanl.rendermesh.world.sync.MAX_PARTS
import io.github.micheanl.rendermesh.world.sync.MAX_RESOURCE
import io.github.micheanl.rendermesh.world.sync.Motion
import io.github.micheanl.rendermesh.world.sync.Placement
import io.github.micheanl.rendermesh.world.sync.modelId
import io.github.micheanl.rendermesh.world.sync.vector
import io.netty.buffer.Unpooled
import net.minecraft.network.FriendlyByteBuf

internal data class BodyState(
    val mass: Double, val gravity: Double, val friction: Double, val drag: Double,
    val projectileMass: Double, val motion: Motion,
)

internal class SavedModel(
    val key: String, val resource: String, val placement: Placement, val appearance: Appearance,
    val clip: Clip?, val local: List<Aabb>, val animated: Boolean, val bounce: Double,
    val body: BodyState?, val simulation: ByteArray?, val behavior: String?, val parts: Map<String, Aabb>,
    val simulationHash: String?,
) {
    init {
        modelId(key)
        modelId(resource)
        behavior?.let(::modelId)
        require(parts.size <= MAX_ZONES)
        require(simulationHash == null || simulation != null && simulationHash.length == 64)
        require(bounce in 0.0..1.0 && !(animated && local.isNotEmpty()))
        require(local.size <= MAX_PARTS && (body == null || animated || local.isNotEmpty()))
        require(local.all { it.width > 0 && it.height > 0 && it.depth > 0 })
    }
}

internal object ModelArchive {
    private const val HEADER = 20
    private const val MAX_TOTAL = 32 shl 20
    private const val MAX_ENTRY = 4 shl 20
    private val pack = WorldKernel("world_pack")
    private val unpack = WorldKernel("world_unpack")

    fun encode(models: Collection<SavedModel>): ByteArray {
        val output = FriendlyByteBuf(Unpooled.buffer(256, MAX_TOTAL))
        try {
            for (model in models.sortedBy { it.key }) {
                val mark = output.writerIndex()
                output.writeIntLE(0)
                output.put(model)
                val length = output.writerIndex() - mark - 4
                require(length <= MAX_ENTRY) { "World model exceeds the save record limit" }
                output.setIntLE(mark, length)
            }
            val scratch = WorldBuffers()
            val input = scratch.buffer(0, output.readableBytes())
            output.readBytes(input)
            val archive = pack(input, null, null, scratch.buffer(3, input.capacity() + HEADER))
            return ByteArray(archive.remaining()).also { archive.get(it) }
        } finally {
            output.release()
        }
    }

    fun decode(bytes: ByteArray): List<SavedModel> {
        require(bytes.size in HEADER..MAX_TOTAL + HEADER)
        val scratch = WorldBuffers()
        val data = unpack(scratch.buffer(0, bytes.size).put(bytes), null, null, scratch.buffer(3, bytes.size - HEADER))
        val input = FriendlyByteBuf(Unpooled.wrappedBuffer(data.order(java.nio.ByteOrder.BIG_ENDIAN)))
        val keys = hashSetOf<String>()
        try {
            return buildList {
                while (input.isReadable) {
                    val part = FriendlyByteBuf(input.readSlice(input.readIntLE()))
                    val state = part.model()
                    require(!part.isReadable && keys.add(state.key)) { "Invalid or repeated model record" }
                    add(state)
                }
            }
        } finally {
            input.release()
        }
    }

    private fun FriendlyByteBuf.put(state: SavedModel) {
        writeUtf(state.key, MAX_RESOURCE)
        writeUtf(state.resource, MAX_RESOURCE)
        val point = state.placement
        vector(point.position)
        writeFloat(point.yaw).writeFloat(point.pitch).writeFloat(point.roll)
        vector(point.scale)
        writeBoolean(state.appearance.visible).writeInt(state.appearance.tint).writeBoolean(state.appearance.shadow)
        writeBoolean(state.clip != null)
        state.clip?.let {
            writeUtf(it.name, MAX_NAME)
            writeDouble(it.offset).writeFloat(it.speed).writeBoolean(it.loop).writeBoolean(it.paused)
        }
        writeBoolean(state.animated).writeDouble(state.bounce)
        writeVarInt(state.local.size)
        for (box in state.local) {
            writeDouble(box.minX).writeDouble(box.minY).writeDouble(box.minZ)
            writeDouble(box.maxX).writeDouble(box.maxY).writeDouble(box.maxZ)
        }
        writeBoolean(state.body != null)
        state.body?.let {
            writeDouble(it.mass).writeDouble(it.gravity).writeDouble(it.friction).writeDouble(it.drag)
            writeDouble(it.projectileMass)
            vector(it.motion.velocity)
            writeBoolean(it.motion.grounded)
        }
        writeBoolean(state.simulation != null)
        state.simulation?.let {
            writeUtf(state.simulationHash.orEmpty(), 64)
            writeByteArray(it)
        }
        writeUtf(state.behavior.orEmpty(), MAX_RESOURCE)
        writeVarInt(state.parts.size)
        for ((name, box) in state.parts.toSortedMap()) {
            writeUtf(name, MAX_PART_NAME)
            writeDouble(box.minX).writeDouble(box.minY).writeDouble(box.minZ)
            writeDouble(box.maxX).writeDouble(box.maxY).writeDouble(box.maxZ)
        }
    }

    private fun FriendlyByteBuf.model(): SavedModel {
        val key = readUtf(MAX_RESOURCE)
        val asset = readUtf(MAX_RESOURCE)
        val placement = Placement(vector(), readFloat(), readFloat(), readFloat(), vector())
        val appearance = Appearance(readBoolean(), readInt(), readBoolean())
        val clip = if (readBoolean()) Clip(readUtf(MAX_NAME), 0, readDouble(), readFloat(), readBoolean(), readBoolean()) else null
        val animated = readBoolean()
        val bounce = readDouble()
        val count = readVarInt()
        require(count in 0..MAX_PARTS && count <= readableBytes() / 48)
        val boxes = List(count) { Aabb(readDouble(), readDouble(), readDouble(), readDouble(), readDouble(), readDouble()) }
        val body = if (readBoolean()) BodyState(readDouble(), readDouble(), readDouble(), readDouble(), readDouble(),
            Motion(vector(), readBoolean())) else null
        val simulated = readBoolean()
        val fingerprint = if (simulated) readUtf(64).ifEmpty { null } else null
        val simulation = if (simulated) readByteArray(MAX_ENTRY) else null
        val behavior = readUtf(MAX_RESOURCE).ifEmpty { null }
        val regions = readVarInt()
        require(regions in 0..MAX_ZONES)
        val parts = mutableMapOf<String, Aabb>()
        repeat(regions) {
            val name = readUtf(MAX_PART_NAME)
            require(name.isNotBlank() && name !in parts)
            parts[name] = Aabb(readDouble(), readDouble(), readDouble(), readDouble(), readDouble(), readDouble())
        }
        return SavedModel(key, asset, placement, appearance, clip, boxes, animated, bounce,
            body, simulation, behavior, parts, fingerprint)
    }
}
