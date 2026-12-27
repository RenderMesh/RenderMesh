package io.github.micheanl.rendermesh.io

import java.io.InputStream
import java.nio.ByteBuffer

internal class ByteBufferInputStream(private val data: ByteBuffer) : InputStream() {
    override fun available() = data.remaining()

    override fun read(): Int = if (data.hasRemaining()) data.get().toInt() and 255 else -1

    override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (!data.hasRemaining()) return -1
        val count = minOf(length, data.remaining())
        data.get(bytes, offset, count)
        return count
    }
}
