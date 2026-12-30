package io.github.micheanl.rendermesh.world.interaction

import io.github.micheanl.rendermesh.world.ModelAction
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.resources.Identifier

internal data class ModelRequest(
    val epoch: Long, val sequence: Long, val id: Long, val action: ModelAction, val part: String,
) : CustomPacketPayload {
    init {
        require(epoch > 0 && sequence > 0 && id > 0)
        require(part.length <= MAX_PART_NAME)
    }

    override fun type() = TYPE

    companion object {
        val TYPE = CustomPacketPayload.Type<ModelRequest>(Identifier.fromNamespaceAndPath("rendermesh", "interact_v1"))
        val CODEC: StreamCodec<FriendlyByteBuf, ModelRequest> = StreamCodec.of(
            { buf, value ->
                buf.writeVarLong(value.epoch).writeVarLong(value.sequence).writeVarLong(value.id)
                buf.writeByte(value.action.mask)
                buf.writeUtf(value.part, MAX_PART_NAME)
            },
            { buf ->
                val epoch = buf.readVarLong()
                val sequence = buf.readVarLong()
                val id = buf.readVarLong()
                val mask = buf.readUnsignedByte().toInt()
                val action = requireNotNull(ModelAction.entries.find { it.mask == mask })
                val target = ModelRequest(epoch, sequence, id, action, buf.readUtf(MAX_PART_NAME))
                require(!buf.isReadable)
                target
            },
        )
    }
}
