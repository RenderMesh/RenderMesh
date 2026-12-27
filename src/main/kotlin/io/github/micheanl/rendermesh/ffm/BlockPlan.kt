package io.github.micheanl.rendermesh.ffm

import io.github.micheanl.rendermesh.internal.storage.NativeBuffer
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment.NULL
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN

internal class BlockPlan : AutoCloseable {
    private val arena = Arena.ofShared()
    private val layout = arena.allocate(448, 16)
    private val directory = layout.asByteBuffer().order(LITTLE_ENDIAN)
    private val layers = arena.allocate(COUNT * 4L, 16)
    private val masks = layers.asByteBuffer().order(LITTLE_ENDIAN)
    private val camera = arena.allocate(32, 16)
    private val position = camera.asSlice(0, 12)
    private val eye = camera.asByteBuffer().order(LITTLE_ENDIAN)
    private val storage = arena.allocate(BYTES.toLong(), 16)
    private val header = storage.asSlice(0, HEADER.toLong())
    private val palette = storage.asSlice(TABLE.toLong())
    private val samples = arena.allocate(4096 * 8L, 16)
    private val input = samples.asByteBuffer().order(LITTLE_ENDIAN)
    private val materials = NativeBuffer()
    val data: ByteBuffer = storage.asByteBuffer().order(LITTLE_ENDIAN)
    val paletteBytes get() = data.getInt(TABLE) * 64
    val materialCount get() = materials.data.position() / MATERIAL
    var active = false
        private set

    fun reset() {
        layers.fill(0)
        materials.data.clear()
        materials.reserve(MATERIAL * 2).position(MATERIAL * 2)
        data.putInt(TABLE, 0)
        active = false
    }

    fun locate(x: Int, y: Int, z: Int): Boolean {
        eye.clear().putInt(x).putInt(y).putInt(z)
        return locate.invoke(position, NULL, NULL, layout) != 0L
    }

    fun sectionX(i: Int) = directory.getInt(16 + i * 16)
    fun sectionY(i: Int) = directory.getInt(20 + i * 16)
    fun sectionZ(i: Int) = directory.getInt(24 + i * 16)
    fun slot(i: Int) = directory.getInt(28 + i * 16)

    fun material(): ByteBuffer? = if (materialCount < LIMIT) materials.reserve(MATERIAL) else null

    fun sample(id: Int, tint: Int) {
        input.putInt(id).putInt(tint)
    }

    fun clear(slot: Int) {
        masks.putInt(slot * 4, 0)
    }

    fun encode(slot: Int): Boolean {
        check(!input.hasRemaining())
        input.clear()
        val destination = storage.asSlice(HEADER + slot * SECTION.toLong(), SECTION.toLong())
        val mask = encode.invoke(samples, materials.readOnly().segment(), palette, destination).toInt()
        masks.putInt(slot * 4, mask)
        return mask != 0
    }

    fun index(): Boolean {
        val flags = index.invoke(layout, layers, NULL, header).toInt()
        active = flags and 2 != 0
        return flags and 1 != 0
    }

    fun camera(x: Double, y: Double, z: Double, flags: Int, target: ByteBuffer) {
        eye.clear().putDouble(x).putDouble(y).putDouble(z).putInt(flags)
        view.invoke(layout, camera, NULL, target.segment())
    }

    override fun close() {
        materials.use { arena.close() }
    }

    companion object {
        const val COUNT = 27
        const val HEADER = 8 * 16
        const val SECTION = 4096 * 4
        const val TABLE = HEADER + COUNT * SECTION
        private const val LIMIT = 8192
        private const val MATERIAL = 160
        const val BYTES = TABLE + LIMIT * 64
        private val locate = Kernel("locate_blocks")
        private val encode = Kernel("encode_section", true)
        private val index = Kernel("index_blocks")
        private val view = Kernel("block_camera")
    }
}
