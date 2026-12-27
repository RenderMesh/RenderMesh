package io.github.micheanl.rendermesh.material

import io.github.micheanl.rendermesh.ffm.Decoding
import java.lang.foreign.Arena
import java.nio.ByteBuffer

class TextureImage internal constructor(
    private val encoded: ByteBuffer, extent: Long = Decoding.extent(encoded), prepared: Pixels? = null,
) {
    val byteSize = encoded.remaining()
    val bytes: ByteBuffer get() = encoded.asReadOnlyBuffer()
    internal val width = extent.toInt()
    internal val height = (extent ushr 32).toInt()
    internal val pixelBytes = Math.multiplyExact(Math.multiplyExact(width, height), 4)
    private var ready = prepared
    @Volatile private var flags = prepared?.properties ?: -1
    internal val hasGreen get() = flags and 2 != 0
    internal val hasBlue get() = flags and 4 != 0
    internal val hasPartialAlpha get() = flags and 8 != 0

    internal class Pixels(
        private var owner: AutoCloseable?, val data: ByteBuffer, val properties: Int,
    ) : AutoCloseable {
        val opaque get() = properties and 1 != 0
        @Synchronized
        override fun close() {
            owner?.close()
            owner = null
        }
    }

    internal fun prepare() {
        check(ready == null)
        ready = decode(Arena.ofShared())
    }

    @Synchronized
    internal fun pixels(): Pixels = ready?.also { ready = null } ?: decode(Arena.ofConfined())

    @Synchronized
    internal fun <T> readPixels(read: (ByteBuffer) -> T): T {
        val cached = ready
        if (cached != null) return read(cached.data.asReadOnlyBuffer())
        return decode(Arena.ofConfined()).use { read(it.data.asReadOnlyBuffer()) }
    }

    @Synchronized
    internal fun discard() {
        ready?.close()
        ready = null
    }

    private fun decode(arena: Arena): Pixels {
        try {
            val target = arena.allocate(pixelBytes.toLong(), 16)
            val properties = Decoding.pixels(encoded, target)
            flags = properties
            return Pixels(arena, target.asByteBuffer(), properties)
        } catch (failure: Throwable) {
            arena.close()
            throw failure
        }
    }
}
