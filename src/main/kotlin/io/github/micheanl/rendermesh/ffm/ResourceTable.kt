package io.github.micheanl.rendermesh.ffm

import io.github.micheanl.rendermesh.internal.storage.NativeBuffer
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.JAVA_INT
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN

internal class ResourceTable(private val format: Int) : AutoCloseable {
    private val entries = NativeBuffer()
    val data get() = entries.optionalView()

    fun include(path: String, resource: ByteBuffer?) {
        val key = path.toByteArray()
        val bytes = Math.addExact(8 + key.size, resource?.remaining() ?: 0)
        val dest = entries.reserve(bytes).putInt(key.size).putInt(resource?.remaining() ?: -1).put(key)
        if (resource != null) dest.put(resource.slice())
    }

    fun sprite(path: String, width: Int, height: Int, pixels: ByteBuffer) {
        val key = path.toByteArray()
        val size = Math.addExact(8, pixels.remaining())
        val dest = entries.reserve(Math.addExact(8 + key.size, size))
        dest.putInt(key.size).putInt(size).put(key).putInt(width).putInt(height).put(pixels.slice())
    }

    fun request(
        input: ByteBuffer, path: String = "", stage: Int = 0, context: ByteBuffer? = null,
        resolve: (kind: Int, name: String) -> Boolean,
    ) = read(input, path, stage, context) { names ->
        var skip = 0
        while (names.hasRemaining()) {
            val kind = names.int
            val alternatives = names.int
            val length = names.int
            if (skip == 0) {
                val name = String(ByteArray(length).also { names.get(it) }, Charsets.UTF_8)
                if (resolve(kind, name)) skip = alternatives
            } else {
                names.position(names.position() + length)
                --skip
            }
        }
    }

    override fun close() = entries.close()

    private fun <T> read(
        input: ByteBuffer, path: String, stage: Int, context: ByteBuffer?, parse: (ByteBuffer) -> T,
    ): T = Arena.ofConfined().use { arena ->
        val source = arena.input(input)
        val meta = arena.allocateFrom(JAVA_INT, format, stage)
        val key = when {
            context != null -> arena.input(context)
            path.isEmpty() -> MemorySegment.NULL
            else -> arena.allocateFrom(path).let { it.asSlice(0, it.byteSize() - 1) }
        }
        var buffer = arena.allocate(1024, 8)
        val size = manifest.invoke(source, key, meta, buffer)
        if (size > buffer.byteSize()) {
            buffer = arena.allocate(size, 8)
            check(manifest.invoke(source, key, meta, buffer) == size)
        }
        parse(buffer.asSlice(0, size).asByteBuffer().order(LITTLE_ENDIAN))
    }

    companion object {
        private val manifest = Kernel("scene_resources")
        private val catalog = ResourceTable(13)

        fun <T> items(input: ByteBuffer, read: (ByteBuffer) -> T): T = catalog.read(input, "", 0, null, read)

        fun palettes(input: ByteBuffer, read: (ByteBuffer) -> Unit) = catalog.read(input, "", 1, null, read)

        fun geometry(input: ByteBuffer, read: (ByteBuffer) -> Unit) = catalog.read(input, "", 2, null, read)

        fun textureSet(input: ByteBuffer, read: (ByteBuffer) -> Unit) = catalog.read(input, "", 3, null, read)
    }
}

internal fun ByteBuffer.text(): String = String(ByteArray(int).also { get(it) }, Charsets.UTF_8)
