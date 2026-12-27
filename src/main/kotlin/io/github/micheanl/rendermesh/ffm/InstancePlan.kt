package io.github.micheanl.rendermesh.ffm

import io.github.micheanl.rendermesh.geometry.BoundingSphere
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.joml.Matrix4x3dc
import org.joml.Vector3fc

internal class InstancePlan : AutoCloseable {
    private val clip = Matrix4f()
    private var arena: Arena? = null
    private var capacity = 0
    private var groups = 0
    private lateinit var frame: ByteBuffer
    private lateinit var instances: ByteBuffer
    private lateinit var result: ByteBuffer
    private var transforms: ByteBuffer? = null
    private var metrics: ByteBuffer? = null
    var viewportWidth = 0
    var viewportHeight = 0
    var pixelError = 0.5f
    private var previous = 0
    val populated get() = previous != 0
    val batchCount get() = orderOffset / RANGE
    private var orderOffset = 0
    private var boxes = 0
    var emitters = 0
        private set
    var visible = 0
        private set
    var draws = 0
        private set

    private fun resize(total: Int, batches: Int, entities: Boolean) {
        if (capacity >= total && groups >= batches && (!entities || transforms != null)) return
        val size = if (total > capacity) maxOf(total, capacity * 2, 64) else capacity
        val count = if (batches > groups) maxOf(batches, groups * 2, 4) else groups
        val next = Arena.ofConfined()
        fun allocate(bytes: Long): ByteBuffer {
            require(bytes <= Int.MAX_VALUE) { "Instance stream is too large" }
            return next.allocate(bytes, 16).asByteBuffer().order(LITTLE_ENDIAN)
        }
        try {
            val camera = allocate(CAMERA + count * BATCH * 2)
            val input = allocate(size.toLong() * INSTANCE)
            val ranges = allocate(count * RANGE.toLong() + size * DRAW)
            val rows = if (entities || transforms != null) allocate(size * STRIDE.toLong()) else null
            arena?.close()
            arena = next
            capacity = size
            groups = count
            frame = camera
            instances = input
            result = ranges
            transforms = rows
            metrics = if (rows != null) allocate(16L + size * 28L) else null
        } catch (failure: Throwable) {
            next.close()
            throw failure
        }
    }

    fun begin(
        total: Int, batches: Int, view: Matrix4fc, projection: Matrix4fc,
        x: Double, y: Double, z: Double, fog: Double, shadowDistance: Double, entities: Boolean, zeroToOne: Boolean,
    ) {
        resize(total, batches, entities)
        clip.set(projection).mul(view).get(0, frame.clear())
        frame.position(64).putDouble(x).putDouble(y).putDouble(z).putDouble(fog).putDouble(shadowDistance)
            .putInt(if (entities) 2 else 0).putInt(if (zeroToOne) 1 else 0)
        boxes = if (entities) Math.toIntExact(batches * BATCH) else 0
        instances.clear()
        result.clear()
        orderOffset = batches * RANGE
        reset()
    }

    fun reset() {
        previous = 0
        emitters = 0
        visible = 0
        draws = 0
    }

    fun add(matrix: Matrix4x3dc, tint: Vector3fc, light: Int, index: Int, castsShadow: Boolean) {
        val start = instances.position()
        matrix.get(start, instances)
        val ortho = matrix.properties() and Matrix4x3dc.PROPERTY_ORTHONORMAL.toInt() != 0
        val flags = (if (castsShadow) 1 else 0) or (if (ortho) 2 else 0)
        instances.position(start + 96).putFloat(tint.x()).putFloat(tint.y()).putFloat(tint.z())
            .putInt(light).putInt(index).putInt(flags)
    }

    fun batch(
        bounds: BoundingSphere, margin: Float, sort: Boolean, emits: Boolean = false, castsShadow: Boolean = false,
        poseGroup: Int = 0, limits: ByteBuffer? = null,
    ) {
        val end = instances.position()
        val flags = (if (sort) 1 else 0) or (if (emits) 2 else 0) or (if (castsShadow) 4 else 0)
        if (emits) emitters++
        if (boxes != 0) {
            val start = frame.position() + boxes
            if (limits != null) frame.put(start, limits, 0, BATCH.toInt())
            else frame.putFloat(start, Float.NaN)
        }
        frame.putFloat(bounds.x).putFloat(bounds.y).putFloat(bounds.z).putFloat(bounds.radius + margin)
            .putInt((end - previous) / INSTANCE).putInt(flags or (poseGroup shl 3))
        previous = end
    }

    fun execute(mapped: ByteBuffer? = null) {
        if (previous == 0) return
        val count = previous / INSTANCE
        val rows = MemorySegment.ofBuffer(mapped ?: checkNotNull(transforms)).asSlice(0, count * STRIDE.toLong())
        val ranges = MemorySegment.ofBuffer(result).asSlice(0, orderOffset + count * DRAW.toLong())
        frame.position(frame.position() + boxes)
        val sizes = prepare.invoke(MemorySegment.ofBuffer(instances.flip()), MemorySegment.ofBuffer(frame.flip()), ranges, rows)
        visible = sizes.toInt()
        draws = (sizes ushr 32).toInt()
        check(visible in 0..count && draws in 0..visible)
    }

    val input get() = instances.segment()
    val parameters get() = frame.segment()

    fun first(group: Int) = result.getInt(group * RANGE)
    fun count(group: Int) = result.getInt(group * RANGE + 4)
    fun clipped(group: Int) = result.getInt(group * RANGE + 8)
    fun fogged(group: Int) = result.getInt(group * RANGE + 12) != 0
    fun distance(draw: Int) = result.getDouble(orderOffset + draw * DRAW)
    fun group(draw: Int) = result.getInt(orderOffset + draw * DRAW + 8)
    fun source(draw: Int) = result.getInt(orderOffset + draw * DRAW + 12)
    fun row(draw: Int) = result.getInt(orderOffset + draw * DRAW + 16)

    fun poseOwner(first: Int) = row(first)
    fun compatible(first: Int) = result.getInt(orderOffset + first * DRAW + 20)

    fun commands(first: Int, count: Int): MemorySegment =
        result.segment().asSlice(orderOffset + first.toLong() * DRAW, count.toLong() * DRAW)

    fun copyRows(first: Int, count: Int, target: MemorySegment) {
        val rows = MemorySegment.ofBuffer(checkNotNull(transforms))
        MemorySegment.copy(rows, first * STRIDE.toLong(), target, 0, count * STRIDE.toLong())
    }

    inline fun detail(first: Int, count: Int, error: Float, reduced: Boolean, bounds: (Int, ByteBuffer) -> Boolean): Boolean {
        if (pixelError <= 0f || viewportWidth <= 0 || viewportHeight <= 0) return false
        val limits = checkNotNull(metrics).clear().putFloat(viewportWidth.toFloat()).putFloat(viewportHeight.toFloat())
            .putFloat(error).putFloat(if (reduced) pixelError else pixelError * 0.85f)
        for (i in first until first + count) if (!bounds(group(i), limits)) return false
        return projectDetail(first, count, limits)
    }

    private fun projectDetail(first: Int, count: Int, limits: ByteBuffer): Boolean {
        val rows = checkNotNull(transforms).slice(first * STRIDE, count * STRIDE)
        return project.invoke(rows.segment(), frame.slice(0, 64).segment(), limits.flip().segment(), MemorySegment.NULL) == 1L
    }

    fun transform(draw: Int, out: Matrix4f) {
        val data = checkNotNull(transforms)
        val base = draw * STRIDE
        out.set(
            data.getFloat(base), data.getFloat(base + 16), data.getFloat(base + 32), 0f,
            data.getFloat(base + 4), data.getFloat(base + 20), data.getFloat(base + 36), 0f,
            data.getFloat(base + 8), data.getFloat(base + 24), data.getFloat(base + 40), 0f,
            data.getFloat(base + 12), data.getFloat(base + 28), data.getFloat(base + 44), 1f,
        )
    }

    override fun close() {
        reset()
        arena?.close()
        arena = null
        transforms = null
        metrics = null
        groups = 0
        capacity = 0
    }

    companion object {
        const val STRIDE = 64
        private const val CAMERA = 112
        private const val BATCH = 24L
        private const val INSTANCE = 120
        private const val RANGE = 16
        private const val DRAW = 24
        private val project = Kernel("project_detail")
        private val prepare = Kernel("plan_instances", true)
    }
}
