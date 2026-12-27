package io.github.micheanl.rendermesh.io

import io.github.micheanl.rendermesh.internal.storage.NativeBuffer
import java.io.InputStream
import java.nio.ByteBuffer

fun interface StreamResolver {
    fun open(path: String): InputStream?
}

internal class ModelStreams(private val source: StreamResolver) : AutoCloseable {
    private val entries = HashMap<String, NativeBuffer?>()
    private val scratch = ByteArray(16384)

    fun read(path: String): ByteBuffer? {
        if (path !in entries) {
            val stream = source.open(path)
            if (stream == null) entries[path] = null
            else stream.use {
                val buffer = NativeBuffer()
                entries[path] = buffer
                buffer.readFrom(it, scratch)
            }
        }
        return entries[path]?.readOnly()
    }

    override fun close() {
        for (buffer in entries.values) buffer?.close()
        entries.clear()
    }
}

internal fun NativeBuffer.readFrom(input: InputStream, scratch: ByteArray, limit: Int = Int.MAX_VALUE) {
    var remaining = limit
    while (true) {
        val count = input.read(scratch)
        if (count < 0) return
        require(count in 1..remaining) { "Invalid stream size or resource limit exceeded" }
        reserve(count).put(scratch, 0, count)
        remaining -= count
    }
}
