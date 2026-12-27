package io.github.micheanl.rendermesh.internal.storage

import java.lang.foreign.Arena
import java.lang.ref.Cleaner
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN

internal val storageCleaner: Cleaner = Cleaner.create()

internal class NativeBuffer : AutoCloseable {
    private var arena: Arena? = null
    var data: ByteBuffer = ByteBuffer.allocate(0)
        private set

    fun attach(buffer: ByteBuffer) {
        check(arena == null && data.position() == 0)
        data = buffer.position(buffer.limit())
    }

    fun reserve(bytes: Int): ByteBuffer {
        if (data.remaining() < bytes) {
            val needed = Math.addExact(data.position(), bytes)
            val growth = (data.capacity() * 2L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            replace(maxOf(4096, needed, growth)) { it.put(data.flip()) }
        }
        return data
    }

    inline fun replace(size: Int, copy: (ByteBuffer) -> Unit) {
        val next = Arena.ofShared()
        try {
            val buffer = next.allocate(size.toLong(), 16).asByteBuffer().order(LITTLE_ENDIAN)
            copy(buffer)
            arena?.close()
            arena = next
            data = buffer
        } catch (failure: Throwable) {
            next.close()
            throw failure
        }
    }

    fun attribute(count: Int, stride: Int): ByteBuffer {
        val end = Math.multiplyExact(count, stride)
        return reserve(maxOf(0, end - data.position())).position(end - stride)
    }

    fun block(first: Int, count: Int, stride: Int): ByteBuffer {
        val start = Math.multiplyExact(first, stride)
        val size = Math.multiplyExact(count, stride)
        val end = Math.addExact(start, size)
        require(start >= data.position())
        return reserve(end - data.position()).position(end).slice(start, size).order(data.order())
    }

    fun pad(count: Int, stride: Int) {
        if (data.position() == 0) return
        val length = Math.multiplyExact(count, stride)
        reserve(length - data.position()).position(length)
    }

    fun optionalView(): ByteBuffer? = if (data.position() == 0) null else readOnly()

    fun readOnly(): ByteBuffer = data.slice(0, data.position()).asReadOnlyBuffer().order(LITTLE_ENDIAN)

    override fun close() {
        arena?.close()
        arena = null
    }
}
