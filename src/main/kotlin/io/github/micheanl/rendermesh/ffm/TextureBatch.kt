package io.github.micheanl.rendermesh.ffm

import io.github.micheanl.rendermesh.material.TextureImage
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.JAVA_INT
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.util.concurrent.atomic.AtomicInteger

internal class TextureBatch private constructor(private val pixels: MemorySegment, private val arena: Arena) : AutoCloseable {
    private val owners = AtomicInteger(1)

    private fun retain(offset: Int, length: Int, flags: Int): TextureImage.Pixels {
        val data = pixels.asSlice(offset.toLong(), length.toLong()).asByteBuffer()
        val lease = TextureImage.Pixels(this, data, flags)
        owners.incrementAndGet()
        return lease
    }

    override fun close() {
        if (owners.decrementAndGet() == 0) arena.close()
    }

    private fun images(source: ByteBuffer, layout: ByteBuffer, staged: MutableList<TextureImage>): Map<Int, TextureImage> {
        val result = HashMap.newHashMap<Int, TextureImage>(layout.remaining() / STRIDE)
        while (layout.hasRemaining()) {
            val start = layout.int
            val encoded = source.slice(start, layout.int).asReadOnlyBuffer()
            val extent = layout.long
            val offset = layout.int
            val flags = layout.int
            val length = extent.toInt() * (extent ushr 32).toInt() * 4
            val ready = if (offset < 0) null else retain(offset, length, flags)
            try {
                val image = TextureImage(encoded, extent, ready)
                result[start] = image
                if (ready != null) staged.add(image)
            } catch (failure: Throwable) {
                ready?.close()
                throw failure
            }
        }
        return result
    }

    companion object {
        const val MAP_STRIDE = 48
        private const val STRIDE = 24
        private val plan = Kernel("plan_textures")
        private val decode = Kernel("decode_textures", true)

        fun prepare(
            source: ByteBuffer, maps: ByteBuffer, limit: Int, staged: MutableList<TextureImage>,
        ): Pair<Map<Int, TextureImage>, Int> = Arena.ofConfined().use { scratch ->
            val encoded = MemorySegment.ofBuffer(source)
            val layout = scratch.allocate(maps.remaining().toLong() / MAP_STRIDE * STRIDE, 8)
            val plan = plan.invoke(encoded, MemorySegment.ofBuffer(maps), scratch.allocateFrom(JAVA_INT, limit), layout)
            val entries = layout.asSlice(0, (plan ushr 32) * STRIDE)
            val size = plan.toInt()
            val arena = Arena.ofShared()
            val batch = try {
                TextureBatch(arena.allocate(size.toLong(), 16), arena)
            } catch (failure: Throwable) {
                arena.close()
                throw failure
            }
            batch.use {
                if (size > 0) check(decode.invoke(encoded, MemorySegment.NULL, entries, batch.pixels) == size.toLong())
                batch.images(source, entries.asByteBuffer().order(LITTLE_ENDIAN), staged) to size
            }
        }
    }
}
