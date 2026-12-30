package io.github.micheanl.rendermesh.world.storage

import com.mojang.serialization.Codec
import io.github.micheanl.rendermesh.mixins.level.SavedDataAccess
import java.nio.ByteBuffer
import java.nio.file.Files
import net.minecraft.resources.Identifier
import net.minecraft.server.level.ServerLevel
import net.minecraft.util.datafix.DataFixTypes
import net.minecraft.world.level.saveddata.SavedData
import net.minecraft.world.level.saveddata.SavedDataType

internal class WorldData(initial: ByteArray) : SavedData() {
    var bytes = initial
        private set

    fun replace(next: ByteArray) {
        if (bytes.contentEquals(next)) return
        bytes = next
        setDirty()
    }

    companion object {
        private val codec = Codec.BYTE_BUFFER.fieldOf("models").codec().xmap(
            { input -> WorldData(ByteArray(input.remaining()).also { input.get(it) }) },
            { data: WorldData -> ByteBuffer.wrap(data.bytes) },
        )
        val TYPE = SavedDataType(Identifier.fromNamespaceAndPath("rendermesh", "models"),
            { WorldData(ModelArchive.encode(emptyList())) }, codec, DataFixTypes.SAVED_DATA_COMMAND_STORAGE)

        fun read(level: ServerLevel): WorldData? {
            val storage = level.dataStorage
            storage.get(TYPE)?.let { return it }
            val path = (storage as SavedDataAccess).`rendermesh$dataFile`(TYPE.id())
            return if (Files.notExists(path)) null else WorldData(ByteArray(0))
        }
    }
}
