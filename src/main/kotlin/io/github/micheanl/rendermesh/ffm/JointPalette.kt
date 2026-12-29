package io.github.micheanl.rendermesh.ffm

import io.github.micheanl.rendermesh.animation.Skeleton
import io.github.micheanl.rendermesh.geometry.BoundingSphere
import io.github.micheanl.rendermesh.geometry.Mesh
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.util.Objects
import org.joml.Matrix4f
import org.joml.Matrix4fc

internal class JointLayout(skeleton: Skeleton, order: IntArray) {
    val data: MemorySegment

    init {
        val layout = Arena.ofAuto().allocate(skeleton.size.toLong() * BONE_BYTES, 16)
        val buffer = layout.asByteBuffer().order(LITTLE_ENDIAN)
        val slots = IntArray(order.size)
        for (slot in order.indices) {
            val index = order[slot]
            val joint = skeleton.joints[index]
            val start = slot * BONE_BYTES
            joint.rest.get(start, buffer)
            joint.inverseRest.get(start + MATRIX_BYTES, buffer)
            joint.binding?.get(start + 2 * MATRIX_BYTES, buffer)
            val parent = if (joint.parent < 0) -1 else slots[joint.parent]
            buffer.position(start + 3 * MATRIX_BYTES).putInt(index).putInt(parent).putInt(if (joint.binding == null) 0 else 1)
            slots[index] = slot
        }
        data = layout.asReadOnly()
    }

    private companion object {
        const val BONE_BYTES = 208
    }
}

internal class JointBoxes(mesh: Mesh, count: Int) {
    val data = Arena.ofAuto().allocate((count + 1L) * 24L, 16)

    init {
        check(build.invoke(mesh.vertices.segment(), mesh.weights.segment(), MemorySegment.NULL, data) == mesh.vertexCount.toLong())
    }

    private companion object {
        val build = Kernel("joint_boxes")
    }
}

internal class SkinBounds(sphere: BoundingSphere, sphericalMargin: Float, extended: Boolean, boxes: JointBoxes?) {
    val input = boxes?.data ?: MemorySegment.NULL
    val output = if (boxes == null) MemorySegment.NULL else Arena.ofAuto().allocate(24, 16)
    val current = if (boxes == null) null else output.asByteBuffer().order(LITTLE_ENDIAN)
    val data: MemorySegment = Arena.ofAuto().allocate(24, 8)
    var margin = 0f
        private set
    var maxScale = 1f
        private set

    init {
        data.asByteBuffer().order(LITTLE_ENDIAN).putFloat(sphere.x).putFloat(sphere.y).putFloat(sphere.z)
            .putFloat(sphere.radius).putFloat(sphericalMargin).putInt(if (extended) 1 else 0)
    }

    fun set(packed: Long) {
        margin = Float.fromBits(packed.toInt())
        maxScale = if (packed == 0L) 1f else Float.fromBits((packed ushr 32).toInt())
    }
}

internal class JointPalette(private val size: Int) {
    private val bytes = size.toLong() * MATRIX_BYTES
    private val arena = Arena.ofAuto()
    private val storage = arena.allocate(bytes * 3, 16)
    private val deltas = storage.asSlice(0, bytes)
    val inputs = deltas.asReadOnly()
    private val result = storage.asSlice(bytes)
    val palette: MemorySegment = result.asSlice(bytes).asReadOnly()
    private val dual by lazy(LazyThreadSafetyMode.NONE) { arena.allocate(size * 32L, 16) }
    private var rotated = false
    private val local = deltas.asByteBuffer().order(LITTLE_ENDIAN)
    private val world = result.asByteBuffer().order(LITTLE_ENDIAN)
    private val matrices = palette.asByteBuffer().order(LITTLE_ENDIAN)
    private val scratch = Matrix4f()
    private val targets by lazy(LazyThreadSafetyMode.NONE) { Targets(arena.allocate(bytes, 16)) }
    val overrides: MemorySegment get() = targets.data
    private val views = arrayOfNulls<Matrix4f>(size)
    private val used = IntArray(size)
    private var cached = 0
    private var modified = 0
    var active = false
        private set

    fun localDelta(index: Int, out: Matrix4f): Matrix4f {
        val offset = Objects.checkIndex(index, size) * MATRIX_BYTES
        return if (local.getFloat(offset + MATRIX_BYTES - Float.SIZE_BYTES) == 0f) out.identity() else out.set(offset, local)
    }

    fun set(index: Int, delta: Matrix4fc): Boolean {
        val offset = Objects.checkIndex(index, size) * MATRIX_BYTES
        val empty = local.getFloat(offset + MATRIX_BYTES - Float.SIZE_BYTES) == 0f
        if (delta.equals(identity, 0f)) {
            if (empty) return false
            deltas.asSlice(offset.toLong(), MATRIX_BYTES.toLong()).fill(0)
            --modified
        } else {
            if (!empty && scratch.set(offset, local).equals(delta, 0f)) return false
            delta.get(offset, local)
            if (empty) ++modified
        }
        return true
    }

    fun sample(tracks: AnimationTracks, frame: AnimationFrame, time: Float): Long {
        val changes = tracks.sample(frame, time, deltas)
        modified += changes.toInt()
        return changes ushr 32
    }

    fun reset(): Boolean {
        if (modified == 0) return false
        deltas.fill(0)
        modified = 0
        return true
    }

    fun copyFrom(source: JointPalette): Int {
        var count = 0
        var offset = deltas.mismatch(source.deltas)
        while (offset >= 0) {
            ++count
            val start = (offset / MATRIX_BYTES + 1) * MATRIX_BYTES
            if (start == bytes) break
            val mismatch = MemorySegment.mismatch(deltas, start, bytes, source.deltas, start, bytes)
            if (mismatch < 0) break
            offset = start + mismatch
        }
        if (count > 0) {
            deltas.copyFrom(source.deltas)
            modified = source.modified
        }
        return count
    }

    fun solve(layout: JointLayout, transforms: Array<out Matrix4fc?>? = null) {
        resolve(layout, if (transforms == null) MemorySegment.NULL else targets.write(transforms))
    }

    fun resolve(layout: JointLayout, overrides: MemorySegment) {
        val flags = evaluate.invoke(layout.data, deltas, overrides, result)
        if (overrides.byteSize() > 0L) deltas.copyFrom(overrides)
        modified = (flags ushr 1).toInt()
        active = flags and 1L != 0L
        rotated = false
        for (slot in 0 until cached) {
            val index = used[slot]
            checkNotNull(views[index]).set(index * MATRIX_BYTES, matrices)
        }
    }

    fun matrix(index: Int): Matrix4fc {
        views[index]?.let { return it }
        val value = Matrix4f().set(index * MATRIX_BYTES, matrices)
        views[index] = value
        used[cached++] = index
        return value
    }

    fun transform(index: Int, rest: Matrix4fc, out: Matrix4f): Matrix4f {
        return scratch.set(Objects.checkIndex(index, size) * MATRIX_BYTES, world).mulAffine(rest, out)
    }

    fun bounds(target: SkinBounds) {
        target.set(if (active) measure.invoke(palette, target.data, target.input, target.output) else 0L)
    }

    fun write(output: ByteBuffer, stride: Int) {
        val rows = MemorySegment.ofBuffer(output).asSlice(0, size.toLong() * stride)
        pack.invoke(palette, MemorySegment.NULL, MemorySegment.NULL, rows)
    }

    fun rotations(): MemorySegment {
        if (!rotated) {
            pack.invoke(palette, MemorySegment.NULL, MemorySegment.NULL, dual)
            rotated = true
        }
        return dual
    }

    private class Targets(val data: MemorySegment) {
        private val buffer = data.asByteBuffer().order(LITTLE_ENDIAN)

        fun write(transforms: Array<out Matrix4fc?>): MemorySegment {
            data.fill(0)
            for (index in transforms.indices) transforms[index]?.get(index * MATRIX_BYTES, buffer)
            return data
        }
    }

    private companion object {
        val identity = Matrix4f()
        val evaluate = Kernel("solve_pose", true)
        val measure = Kernel("skin_bounds")
        val pack = Kernel("pack_joints")
    }
}

private const val MATRIX_BYTES = 64
