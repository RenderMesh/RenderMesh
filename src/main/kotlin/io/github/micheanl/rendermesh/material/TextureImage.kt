package io.github.micheanl.rendermesh.material

import io.github.micheanl.rendermesh.ffm.Decoding
import java.lang.foreign.Arena
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN

class TextureImage private constructor(
    private val encoded: ByteBuffer, private val extent: Long, prepared: Pixels?, private val preserve: Int, private val fill: Int,
) {
    internal constructor(encoded: ByteBuffer, extent: Long = Decoding.extent(encoded), prepared: Pixels? = null) :
        this(encoded, extent, prepared, -1, 0)

    internal fun mask(mask: Int, value: Int): TextureImage {
        if (mask == 0) return this
        return TextureImage(encoded, extent, null, preserve and mask.inv(), (fill and mask.inv()) or (value and mask))
    }

    internal fun filter(pixels: ByteBuffer) {
        if (preserve == -1) return
        val values = pixels.duplicate().order(LITTLE_ENDIAN).asIntBuffer()
        for (i in 0 until values.limit()) values.put(i, (values.get(i) and preserve) or fill)
    }

    val byteSize = encoded.remaining()
    val bytes: ByteBuffer get() = encoded.asReadOnlyBuffer()
    internal val width = extent.toInt()
    internal val height = (extent ushr 32).toInt()
    internal val pixelBytes = Math.multiplyExact(Math.multiplyExact(width, height), 4)
    private var ready = prepared
    @Volatile private var flags = prepared?.properties ?: -1
    internal val hasGreen get() = preserve and 0xff00 != 0 && flags and 2 != 0 || fill and 0xff00 != 0
    internal val hasBlue get() = preserve and 0xff0000 != 0 && flags and 4 != 0 || fill and 0xff0000 != 0
    internal val hasPartialAlpha get() = preserve ushr 24 != 0 && flags and 8 != 0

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
            val pixels = target.asByteBuffer()
            filter(pixels)
            return Pixels(arena, pixels, if (fill ushr 24 == 255) properties or 1 else properties)
        } catch (failure: Throwable) {
            arena.close()
            throw failure
        }
    }
}
