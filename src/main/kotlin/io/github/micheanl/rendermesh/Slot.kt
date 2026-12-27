package io.github.micheanl.rendermesh

import io.github.micheanl.rendermesh.animation.AnimationClip
import io.github.micheanl.rendermesh.animation.Joint
import io.github.micheanl.rendermesh.animation.MorphExpression
import io.github.micheanl.rendermesh.animation.MorphTarget
import io.github.micheanl.rendermesh.animation.secondsFloat
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration
import org.joml.Matrix4f
import org.joml.Matrix4fc

@JvmInline
value class Slot<T : Any> internal constructor(private val address: Long) {
    internal fun resolve(first: Long, end: Long): Int {
        require(address in first until end) { "Slot belongs to another model or channel" }
        return (address - first).toInt()
    }
}

private val nextSlot = AtomicLong()

internal fun allocateSlots(size: Long) = nextSlot.getAndAdd(size)

internal class ModelSlots(joints: Int, morphs: Int, expressions: Int, clips: Int) {
    private val first = allocateSlots(joints.toLong() + morphs + expressions + clips)
    private val morphStart = first + joints
    private val expressionStart = morphStart + morphs
    private val clipStart = expressionStart + expressions
    private val end = Math.addExact(clipStart, clips.toLong())

    fun joint(index: Int): Slot<Joint> = Slot(first + index)
    fun morph(index: Int): Slot<MorphTarget> = Slot(morphStart + index)
    fun expression(index: Int): Slot<MorphExpression> = Slot(expressionStart + index)
    fun clip(index: Int): Slot<AnimationClip> = Slot(clipStart + index)

    fun joint(slot: Slot<Joint>) = slot.resolve(first, morphStart)
    fun morph(slot: Slot<MorphTarget>) = slot.resolve(morphStart, expressionStart)
    fun expression(slot: Slot<MorphExpression>) = slot.resolve(expressionStart, clipStart)
    fun clip(slot: Slot<AnimationClip>) = slot.resolve(clipStart, end)
}

fun Model.joint(name: String): Slot<Joint> {
    val index = skeleton?.indexOf(name) ?: -1
    require(index >= 0) { "Unknown joint: $name" }
    return slots.joint(index)
}

fun Model.bone(role: String): Slot<Joint> {
    val index = skeleton?.indexOfRole(role) ?: -1
    require(index >= 0) { "Unknown bone role: $role" }
    return slots.joint(index)
}

fun Model.morph(name: String): Slot<MorphTarget> = slots.morph(morphNames.requireIndex(name))

fun Model.expression(name: String): Slot<MorphExpression> = slots.expression(expressionNames.requireIndex(name))

fun Model.clip(name: String): Slot<AnimationClip> = slots.clip(clipNames.requireIndex(name))

inline fun ModelState.joint(slot: Slot<Joint>, transform: @ModelDsl Matrix4f.() -> Unit) =
    joint(jointIndex(slot), transform)

fun ModelState.jointTransform(slot: Slot<Joint>, out: Matrix4f): Matrix4f {
    val index = jointIndex(slot)
    return checkNotNull(pose).jointTransform(index, out)
}

operator fun ModelState.set(slot: Slot<Joint>, localDelta: Matrix4fc) {
    val index = jointIndex(slot)
    checkNotNull(pose).set(index, localDelta)
}

operator fun ModelState.get(slot: Slot<MorphTarget>): Float {
    val index = slots.morph(slot)
    return checkNotNull(morphs)[index]
}

operator fun ModelState.set(slot: Slot<MorphTarget>, weight: Float) {
    val index = slots.morph(slot)
    checkNotNull(morphs)[index] = weight
}

fun ModelState.expression(slot: Slot<MorphExpression>, amount: Float) = expressions { this[slot] = amount }

fun ModelState.animate(slot: Slot<AnimationClip>, seconds: Float) = animate(slots.clip(slot), seconds)

fun ModelState.animate(slot: Slot<AnimationClip>, seconds: Float, loop: Boolean) = animate(slots.clip(slot), seconds, loop)

fun ModelState.animate(slot: Slot<AnimationClip>, time: Duration) = animate(slot, time.secondsFloat())

fun ModelState.animate(slot: Slot<AnimationClip>, time: Duration, loop: Boolean) = animate(slot, time.secondsFloat(), loop)
