package io.github.micheanl.rendermesh.animation

import io.github.micheanl.rendermesh.ffm.AnimationFrame
import io.github.micheanl.rendermesh.ffm.AnimationTracks
import io.github.micheanl.rendermesh.ffm.JointPalette
import io.github.micheanl.rendermesh.ffm.SkinBounds
import java.lang.foreign.MemorySegment
import java.nio.ByteBuffer
import org.joml.Matrix4f
import org.joml.Matrix4fc

class Pose(val skeleton: Skeleton) {
    @PublishedApi
    internal val editTransform = Matrix4f()
    internal interface Pending {
        val closed: Boolean
        fun complete()
    }

    private val palette = JointPalette(skeleton.size)
    private var pending: Pending? = null
    internal val devicePose get() = pending?.takeUnless { it.closed }
    private val snapshot by lazy(LazyThreadSafetyMode.NONE) { JointPalette(skeleton.size) }
    private var snapshotRevision = -1L
    private var computed = -1L
    var revision = 0L
        private set

    fun set(joint: Int, localDelta: Matrix4fc) {
        require(localDelta.isAffine && localDelta.isFinite)
        detach()
        if (palette.set(joint, localDelta)) ++revision
    }

    internal fun sample(tracks: AnimationTracks, frame: AnimationFrame, time: Float) {
        detach()
        revision += palette.sample(tracks, frame, time)
    }

    fun copyFrom(source: Pose) {
        require(source.skeleton.size == skeleton.size)
        if (source === this) return
        detach()
        revision += palette.copyFrom(if (source.devicePose == null) source.palette else source.update())
    }

    fun reset() {
        detach()
        if (palette.reset()) ++revision
    }

    fun setJointTransforms(transforms: Array<out Matrix4fc?>) {
        require(transforms.size == skeleton.size)
        require(transforms.all { it == null || it.isAffine && it.isFinite })
        if (transforms.all { it == null }) return
        detach()
        computed = -1L
        palette.solve(skeleton.layout, transforms)
        ++revision
        computed = revision
    }

    internal inline fun updateJoints(driven: Boolean, device: Pending?, evaluate: (MemorySegment, MemorySegment) -> Unit) {
        val targets = if (driven) palette.overrides else MemorySegment.NULL
        evaluate(if (device == null) update().palette else palette.inputs, targets)
        if (!driven) return
        ++revision
        pending = device
        if (device == null) {
            palette.resolve(skeleton.layout, targets)
            computed = revision
        }
    }

    internal fun detach(owner: Pending? = pending) {
        if (owner == null || owner !== pending) return
        pending = null
        ++revision
    }

    private fun update(): JointPalette {
        devicePose?.let { device ->
            if (snapshotRevision != revision) {
                device.complete()
                snapshot.copyFrom(palette)
                snapshot.resolve(skeleton.layout, palette.overrides)
                snapshotRevision = revision
            }
            return snapshot
        }
        if (computed != revision) {
            palette.solve(skeleton.layout)
            computed = revision
        }
        return palette
    }

    internal fun skin() = update().takeIf { it.active }

    internal fun bounds(target: SkinBounds): Boolean {
        val current = update()
        current.bounds(target)
        return current.active
    }

    internal fun write(output: ByteBuffer, stride: Int) = update().write(output, stride)

    internal fun localDelta(joint: Int, out: Matrix4f) = update().localDelta(joint, out)

    fun matrix(joint: Int): Matrix4fc = update().matrix(joint)

    fun jointTransform(joint: Int, out: Matrix4f): Matrix4f {
        return transform(joint, skeleton.joints[joint].rest, out)
    }

    internal fun transform(joint: Int, rest: Matrix4fc, out: Matrix4f): Matrix4f {
        return update().transform(joint, rest, out)
    }
}
