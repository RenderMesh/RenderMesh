package io.github.micheanl.rendermesh.geometry

import io.github.micheanl.rendermesh.internal.storage.storageCleaner
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.IntBuffer
import java.util.Objects
import kotlin.math.roundToInt
import kotlin.math.sqrt
import org.joml.Vector3dc
import org.joml.Vector3f

class DynamicSurface(val vertexCount: Int, val size: Int) : AutoCloseable {
    init {
        require(vertexCount > 0 && size > 0)
    }

    private val mappingBytes = Math.multiplyExact(vertexCount, Int.SIZE_BYTES)
    internal val vertexBytes = Math.multiplyExact(size, STRIDE)
    val byteSize = mappingBytes.toLong() + vertexBytes
    private val arena = Arena.ofShared()
    private val cleanup = storageCleaner.register(this, arena::close)
    private val mapping = arena.allocate(mappingBytes.toLong(), 16).asByteBuffer().order(ByteOrder.nativeOrder())
    private val storage = arena.allocate(vertexBytes.toLong(), 16)
    private val vertices = storage.asByteBuffer().order(ByteOrder.nativeOrder())
    private val indices = mapping.asIntBuffer()
    private val words = vertices.asIntBuffer()
    private var sealed = false
    private var extent = 0.0
    private var written = 0
    val isClosed get() = !arena.scope().isAlive
    internal interface Resident : AutoCloseable {
        val visibilityRadius: Float
        fun download(target: ByteBuffer): Float
    }

    internal var resident: Resident? = null
    private var synchronized = 0L
    private var measuredRadius = 0f
    val radius: Float get() {
        synchronize()
        return measuredRadius
    }
    internal val visibilityRadius get() = if (synchronized == revision) measuredRadius else resident?.visibilityRadius ?: measuredRadius

    private fun synchronize() {
        val source = resident ?: return
        if (synchronized == revision) return
        measuredRadius = source.download(vertices.duplicate().order(vertices.order()))
        synchronized = revision
    }

    internal fun advance() {
        sealed = true
        ++revision
    }
    var revision = 0L
        private set

    fun bind(vertex: Int, index: Int) {
        check(!sealed) { "Surface mapping already in use" }
        require(index in 0 until size)
        indices.put(vertex, index + 1)
    }

    fun indexOf(vertex: Int) = indices[vertex] - 1

    internal inner class Region(first: Int, private val count: Int) {
        private val start = Objects.checkFromIndexSize(first, count, size)
        val data: MemorySegment = storage.asSlice(start.toLong() * STRIDE, count.toLong() * STRIDE)

        fun allocate(bytes: Long): MemorySegment = arena.allocate(bytes, 16)

        fun complete(squared: Double) {
            require(squared in 0.0..MAX_RADIUS_SQUARED)
            extent = maxOf(extent, squared)
            if (written == start) written += count
        }
    }

    fun set(index: Int, position: Vector3dc, normal: Vector3dc) {
        check(resident == null) { "Cannot overwrite a device surface" }
        val start = Objects.checkIndex(index, size) * STRIDE
        val squared = position.lengthSquared()
        require(normal.isFinite && squared <= MAX_RADIUS_SQUARED)
        vertices.putFloat(start, position.x().toFloat())
            .putFloat(start + 4, position.y().toFloat())
            .putFloat(start + 8, position.z().toFloat())
            .putInt(start + 12, pack(normal.x()) or (pack(normal.y()) shl 8) or (pack(normal.z()) shl 16))
        extent = maxOf(extent, squared)
        if (index == written) written++
    }

    fun position(index: Int, out: Vector3f): Vector3f {
        synchronize()
        return vertices.readPosition(Objects.checkIndex(index, size) * STRIDE, out)
    }

    fun normal(index: Int, out: Vector3f): Vector3f {
        synchronize()
        val bits = vertices.getInt(Objects.checkIndex(index, size) * STRIDE + 12)
        return out.set(bits.toByte() / 127f, (bits shr 8).toByte() / 127f, (bits shr 16).toByte() / 127f)
    }

    fun publish() {
        check(resident == null) { "Device surfaces are published by the solver" }
        check(!isClosed) { "Surface is closed" }
        sealed = true
        val next = sqrt(extent).toFloat()
        measuredRadius = if (written == size) next else maxOf(measuredRadius, next)
        extent = 0.0
        written = 0
        ++revision
    }

    fun writeMapping(buffer: IntBuffer) {
        buffer.put(indices.duplicate())
    }

    fun writeVertices(buffer: IntBuffer) {
        synchronize()
        buffer.put(words.duplicate())
    }

    internal fun mappingView(): ByteBuffer {
        check(!isClosed) { "Surface is closed" }
        sealed = true
        return mapping.asReadOnlyBuffer().order(mapping.order())
    }

    internal val mappingData: MemorySegment get() = MemorySegment.ofBuffer(mapping).asReadOnly()
    internal val vertexData: MemorySegment get() {
        synchronize()
        return storage.asReadOnly()
    }

    internal fun copyVertices(target: ByteBuffer) {
        synchronize()
        target.put(target.position(), vertices, 0, vertexBytes)
    }

    override fun close() {
        if (isClosed) return
        val source = resident
        resident = null
        source.use { cleanup.clean() }
    }

    private fun pack(value: Double) = (value.coerceIn(-1.0, 1.0) * 127.0).roundToInt() and 255

    private companion object {
        const val STRIDE = 16
        val MAX_RADIUS_SQUARED = Float.MAX_VALUE.toDouble() * Float.MAX_VALUE
    }
}
