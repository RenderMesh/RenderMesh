package io.github.micheanl.rendermesh.animation

import io.github.micheanl.rendermesh.ModelBuilder
import io.github.micheanl.rendermesh.ModelDsl
import io.github.micheanl.rendermesh.ModelState
import io.github.micheanl.rendermesh.ffm.AnimationFrame
import io.github.micheanl.rendermesh.ffm.AnimationTracks
import org.joml.Matrix4f
import org.joml.Quaternionf
import org.joml.Vector3f

class AnimationClip private constructor(
    val name: String, val duration: Float, val loop: Boolean, val jointCount: Int, val morphCount: Int,
    val materialCount: Int, private val lastJoint: Int, private val morphEnd: Long, private val steps: Array<Step>,
) {
    internal constructor(
        name: String, duration: Float, loop: Boolean, joints: List<JointChannel>, morphs: List<MorphTrack>,
    ) : this(
        name, duration, loop, joints.size, Math.toIntExact(morphs.sumOf { it.width.toLong() }),
        0, joints.maxOfOrNull { it.index } ?: -1, morphs.lastOrNull()?.run { first.toLong() + width } ?: 0L, compile(joints, morphs),
    )

    internal constructor(
        name: String, duration: Float, loop: Boolean, joints: Int, morphEnd: Int, tracks: AnimationTracks,
    ) : this(name, duration, loop, tracks.jointCount, tracks.morphCount, tracks.materials?.count ?: 0,
        joints - 1, morphEnd.toLong(), arrayOf(tracks.step()))

    internal fun validate(jointCount: Int, morphCount: Int) {
        require(lastJoint < jointCount) { "Animation joint out of range: $name" }
        require(morphEnd <= morphCount) { "Animation morph out of range: $name" }
    }

    internal fun sample(state: ModelState, seconds: Float, repeat: Boolean, work: AnimationSampler) {
        require(seconds.isFinite())
        val time = if (repeat && duration > 0f) seconds.mod(duration) else seconds.coerceIn(0f, duration)
        if (materialCount == 0) state.materials?.reset()
        for (step in steps) step.sample(state, time, work)
    }
}

private fun interface Step {
    fun sample(state: ModelState, time: Float, work: AnimationSampler)
}

private fun AnimationTracks.step() = Step { state, time, work ->
    if (hasJoints) checkNotNull(state.pose).sample(this, work.frame, time)
    else sample(work.frame, time)
    if (hasMorphs) applyMorphs(work.frame, checkNotNull(state.morphs))
    materials?.let { checkNotNull(state.materials).sample(it, work.frame, morphCount) }
}

private fun compile(joints: List<JointChannel>, morphs: List<MorphTrack>): Array<Step> {
    val steps = ArrayList<Step>()
    val bones = ArrayList<JointTrack>()
    val weights = ArrayList<KeyedMorphs>()
    fun flush() {
        if (bones.isEmpty() && weights.isEmpty()) return
        val tracks = AnimationTracks(bones, weights)
        steps.add(tracks.step())
        bones.clear()
        weights.clear()
    }
    for (joint in joints) when (joint) {
        is JointTrack -> bones.add(joint)
        is SampledJoint -> {
            flush()
            steps.add(joint)
        }
    }
    for (track in morphs) when (track) {
        is KeyedMorphs -> weights.add(track)
        is SampledMorphs -> {
            flush()
            steps.add(track)
        }
    }
    flush()
    return steps.toTypedArray()
}

@ModelDsl
class AnimationBuilder internal constructor(private val model: ModelBuilder) {
    private val joints = mutableListOf<JointChannel>()
    private val morphs = mutableListOf<MorphTrack>()
    var loop = false
    var duration = 0f

    internal fun morphIndex(name: String) = model.morphIndex(name)

    fun joint(name: String, configure: JointAnimation.() -> Unit) {
        val index = checkNotNull(model.skeleton) { "Model has no skeleton" }.indexOf(name)
        require(index >= 0) { "Unknown joint: $name" }
        joint(index, configure)
    }

    fun bone(role: String, configure: JointAnimation.() -> Unit) {
        val index = checkNotNull(model.skeleton) { "Model has no skeleton" }.indexOfRole(role)
        require(index >= 0) { "Unknown bone role: $role" }
        joint(index, configure)
    }

    fun joint(index: Int, configure: JointAnimation.() -> Unit) {
        val channels = JointAnimation().apply(configure)
        joints.add(JointTrack(index, channels))
    }

    fun joint(index: Int, duration: Float, sampler: JointSampler) {
        require(duration.isFinite() && duration >= 0f)
        joints.add(SampledJoint(index, duration, sampler))
    }

    fun weights(first: Int, keys: Keyframes) {
        morphs.add(KeyedMorphs(first, keys))
    }

    fun weights(first: Int, count: Int, duration: Float, sampler: MorphSampler) {
        require(count > 0 && duration.isFinite() && duration >= 0f)
        morphs.add(SampledMorphs(first, count, duration, sampler))
    }

    internal fun build(name: String): AnimationClip {
        require(joints.isNotEmpty() || morphs.isNotEmpty()) { "Animation has no channels" }
        require(duration.isFinite() && duration >= 0f)
        val indices = HashSet<Int>(joints.size)
        for (joint in joints) {
            require(joint.index >= 0 && indices.add(joint.index)) { "Invalid or duplicate animation joint: ${joint.index}" }
        }
        require(morphs.all { it.first >= 0 }) { "Invalid morph track index" }
        morphs.sortBy { it.first }
        for (i in 1 until morphs.size) {
            val previous = morphs[i - 1]
            require(previous.first.toLong() + previous.width <= morphs[i].first) { "Overlapping morph tracks" }
        }
        val length = maxOf(duration, joints.maxOfOrNull { it.duration } ?: 0f, morphs.maxOfOrNull { it.duration } ?: 0f)
        return AnimationClip(name, length, loop, joints, morphs)
    }
}

@ModelDsl
class JointAnimation internal constructor() {
    var translation: Keyframes? = null
    var rotation: Keyframes? = null
    var rotationDegrees: Keyframes? = null
    var scale: Keyframes? = null
    val restTranslation = Vector3f()
    val restRotation = Quaternionf()
    val restScale = Vector3f(1f)
}

fun interface MorphSampler {
    fun sample(seconds: Float, component: Int): Float
}

internal sealed class MorphTrack(val first: Int, val width: Int, val duration: Float)

internal class KeyedMorphs(first: Int, val keys: Keyframes) : MorphTrack(first, keys.width, keys.duration)

private class SampledMorphs(first: Int, count: Int, duration: Float, private val source: MorphSampler) :
    MorphTrack(first, count, duration), Step {
    override fun sample(state: ModelState, time: Float, work: AnimationSampler) {
        val seconds = minOf(time, duration)
        val weights = checkNotNull(state.morphs)
        for (i in 0 until width) weights[first + i] = source.sample(seconds, i)
    }
}

fun interface JointSampler {
    fun sample(seconds: Float, localDelta: Matrix4f)
}

internal sealed class JointChannel(val index: Int) {
    abstract val duration: Float
}

private class SampledJoint(index: Int, override val duration: Float, private val source: JointSampler) :
    JointChannel(index), Step {
    override fun sample(state: ModelState, time: Float, work: AnimationSampler) {
        val delta = work.delta.identity()
        source.sample(minOf(time, duration), delta)
        checkNotNull(state.pose).set(index, delta)
    }
}

internal class JointTrack(index: Int, channels: JointAnimation) : JointChannel(index) {
    val translation = channels.translation
    val rotation = channels.rotation
    val rotationDegrees = channels.rotationDegrees
    val scale = channels.scale
    val restTranslation = Vector3f(channels.restTranslation)
    val restRotation = Quaternionf(channels.restRotation).normalize()
    val restScale = Vector3f(channels.restScale)
    val inverse = Matrix4f().translationRotateScale(restTranslation, restRotation, restScale).invertAffine()
    override val duration = maxOf(translation?.duration ?: 0f, rotation?.duration ?: rotationDegrees?.duration ?: 0f, scale?.duration ?: 0f)

    init {
        require(translation != null || rotation != null || rotationDegrees != null || scale != null)
        require(translation == null || translation.width == 3)
        require(rotation == null || rotation.width == 4)
        require(rotationDegrees == null || rotation == null && rotationDegrees.width == 3)
        require(scale == null || scale.width == 3)
        require(inverse.isFinite)
    }
}

internal class AnimationSampler {
    val frame = AnimationFrame()
    val delta = Matrix4f()
}
