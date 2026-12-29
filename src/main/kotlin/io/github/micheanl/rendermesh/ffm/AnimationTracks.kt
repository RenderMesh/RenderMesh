package io.github.micheanl.rendermesh.ffm

import io.github.micheanl.rendermesh.animation.Interpolation
import io.github.micheanl.rendermesh.animation.JointTrack
import io.github.micheanl.rendermesh.animation.KeyedMorphs
import io.github.micheanl.rendermesh.animation.Keyframes
import io.github.micheanl.rendermesh.animation.MaterialCurves
import io.github.micheanl.rendermesh.animation.MorphWeights
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.JAVA_FLOAT
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.util.IdentityHashMap

internal class AnimationTracks {
    val materials: MaterialCurves?
    val jointCount: Int
    val morphCount: Int
    val hasJoints get() = jointCount != 0
    val hasMorphs get() = morphCount != 0
    private val layout: MemorySegment
    private val curves: MemorySegment
    private val ranges: IntArray
    private val frameBytes: Long

    constructor(source: ByteBuffer, readMaterials: () -> MaterialCurves?) {
        val groups = source.int
        val poolBytes = source.int * 4L
        materials = readMaterials()
        ranges = IntArray(groups * 2)
        source.asIntBuffer().get(ranges)
        source.position(source.position() + ranges.size * Int.SIZE_BYTES)
        val start = source.position()
        jointCount = source.getInt(start)
        val width = source.getInt(start + 4)
        morphCount = width - (materials?.width ?: 0)
        frameBytes = (width + 1L) * Float.SIZE_BYTES + jointCount * MATRIX_BYTES.toLong()
        val layoutBytes = 8L + jointCount * TRACK_BYTES + (groups + (materials?.count ?: 0)) * 4L
        val size = Math.toIntExact(layoutBytes + poolBytes)
        val input = MemorySegment.ofBuffer(source.slice(start, size))
        val storage = Arena.ofAuto().allocate(size.toLong(), 16).copyFrom(input).asReadOnly()
        layout = storage.asSlice(0, layoutBytes)
        curves = storage.asSlice(layoutBytes, poolBytes)
        source.position(start + size)
    }

    constructor(joints: List<JointTrack>, morphs: List<KeyedMorphs>) {
        materials = null
        jointCount = joints.size
        ranges = IntArray(morphs.size * 2)
        val arena = Arena.ofAuto()
        val pool = CurvePool()
        val width = Math.toIntExact(morphs.sumOf { it.width.toLong() })
        morphCount = width
        frameBytes = (width + 1L) * Float.SIZE_BYTES + joints.size * MATRIX_BYTES.toLong()
        val records = arena.allocate(8L + joints.size * TRACK_BYTES + morphs.size * 4L, 16)
        val data = records.asByteBuffer().order(LITTLE_ENDIAN)
        data.putInt(joints.size).putInt(width)
        for (track in joints) {
            data.putInt(track.index).putInt(pool[track.translation])
                .putInt(pool[track.rotation ?: track.rotationDegrees]).putInt(pool[track.scale])
            with(track.restTranslation) { data.putFloat(x).putFloat(y).putFloat(z) }
            with(track.restRotation) { data.putFloat(x).putFloat(y).putFloat(z).putFloat(w) }
            with(track.restScale) { data.putFloat(x).putFloat(y).putFloat(z) }
            track.inverse.get(data)
            data.position(data.position() + MATRIX_BYTES)
        }
        for ((index, track) in morphs.withIndex()) {
            ranges[index * 2] = track.first
            ranges[index * 2 + 1] = track.width
            data.putInt(pool[track.keys])
        }
        check(!data.hasRemaining())
        layout = records.asReadOnly()
        curves = pool.pack(arena)
    }

    fun sample(frame: AnimationFrame, time: Float, deltas: MemorySegment = MemorySegment.NULL): Long =
        sample.invoke(layout, curves, frame.prepare(frameBytes, time), deltas)

    fun applyMorphs(frame: AnimationFrame, weights: MorphWeights) {
        var offset = 0
        for (i in ranges.indices step 2) {
            val first = ranges[i]
            repeat(ranges[i + 1]) { weights[first + it] = frame[offset++] }
        }
    }

    private companion object {
        const val TRACK_BYTES = 120L
        const val MATRIX_BYTES = 64
        val sample = Kernel("sample_tracks", true)
    }
}

internal class AnimationFrame {
    private var data = MemorySegment.NULL

    fun prepare(size: Long, time: Float): MemorySegment {
        if (size > data.byteSize()) data = Arena.ofAuto().allocate(size, 16)
        data.set(JAVA_FLOAT, 0, time)
        return data
    }

    operator fun get(index: Int): Float = data.getAtIndex(JAVA_FLOAT, index + 1L)
}

private class CurvePool {
    private val offsets = IdentityHashMap<Keyframes, Int>()
    private var count = 0

    operator fun get(keys: Keyframes?): Int {
        if (keys == null) return 0
        return offsets.getOrPut(keys) {
            val start = count
            count = Math.addExact(count, 4)
            count = Math.addExact(count, keys.data.remaining())
            count = Math.addExact(count, keys.handleCount())
            start + 1
        }
    }

    fun pack(arena: Arena): MemorySegment {
        val bytes = arena.allocate(count.toLong() * Float.SIZE_BYTES, 16)
        val header = bytes.asByteBuffer().order(LITTLE_ENDIAN)
        for ((keys, offset) in offsets) {
            val mode = when (keys.interpolation) {
                Interpolation.STEP -> 0
                Interpolation.LINEAR -> 1
                Interpolation.CUBICSPLINE -> 2
            }
            val handles = keys.handleCount()
            header.position((offset - 1) * Float.SIZE_BYTES)
            header.putInt(keys.size).putInt(keys.width).putInt(mode).putInt(if (handles == 0) 0 else 1)
            val data = MemorySegment.ofBuffer(keys.data)
            val start = header.position().toLong()
            MemorySegment.copy(data, 0, bytes, start, data.byteSize())
            if (handles > 0) {
                val timing = MemorySegment.ofBuffer(checkNotNull(keys.timing))
                MemorySegment.copy(timing, 0, bytes, start + data.byteSize(), handles.toLong() * Float.SIZE_BYTES)
            }
        }
        return bytes.asReadOnly()
    }

    private fun Keyframes.handleCount() = if (timing == null) 0 else (size - 1) * width * 2
}
