package io.github.micheanl.rendermesh.ffm

import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.JAVA_INT
import java.nio.ByteBuffer

internal object Decoding {
    private val extent = Kernel("texture_extent")
    private val channels = Kernel("texture_channels")
    private val layer = Kernel("material_layer")
    private val pixels = Kernel("decode_texture")
    private val inspect = Kernel("inspect_texture")
    private val opaque = Kernel("opaque_texture")
    private val palette = Kernel("apply_palette")

    fun palette(arena: Arena, source: ByteBuffer, key: ByteBuffer, colors: ByteBuffer): ByteBuffer {
        val image = arena.input(source)
        val size = extent.invoke(image, MemorySegment.NULL, MemorySegment.NULL, MemorySegment.NULL)
        val width = size.toInt()
        val height = size ushr 32
        require(width > 0 && height > 0)
        val bytes = (width * 4L + 1) * height
        val output = arena.allocate(bytes + bytes / 16 + 1024, 16)
        val written = palette.invoke(image, arena.input(key), arena.input(colors), output)
        return output.asSlice(0, written).asByteBuffer()
    }

    fun opaque(pixels: ByteBuffer): Boolean =
        inspect.invoke(MemorySegment.ofBuffer(pixels), MemorySegment.NULL, MemorySegment.NULL, MemorySegment.NULL) and 1L != 0L

    fun fillAlpha(pixels: ByteBuffer) {
        opaque.invoke(MemorySegment.NULL, MemorySegment.NULL, MemorySegment.NULL, MemorySegment.ofBuffer(pixels))
    }

    fun extent(source: ByteBuffer): Long =
        extent.invoke(MemorySegment.ofBuffer(source), MemorySegment.NULL, MemorySegment.NULL, MemorySegment.NULL)

    fun channels(source: ByteBuffer): Int =
        channels.invoke(MemorySegment.ofBuffer(source), MemorySegment.NULL, MemorySegment.NULL, MemorySegment.NULL).toInt()

    fun layer(arena: Arena, rgba: ByteBuffer, width: Int, height: Int, heightmap: Boolean): ByteBuffer {
        val output = arena.allocate(rgba.remaining() + 18L, 4)
        val header = arena.allocateFrom(JAVA_INT, width, height, if (heightmap) 1 else 0)
        check(layer.invoke(arena.input(rgba), MemorySegment.NULL, header, output) == output.byteSize())
        return output.asByteBuffer()
    }

    fun pixels(source: ByteBuffer, target: MemorySegment): Int =
        pixels.invoke(MemorySegment.ofBuffer(source), MemorySegment.NULL, MemorySegment.NULL, target).toInt()
}
