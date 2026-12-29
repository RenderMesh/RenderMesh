package io.github.micheanl.rendermesh

import io.github.micheanl.rendermesh.animation.AnimationSampler
import io.github.micheanl.rendermesh.animation.ExpressionWeights
import io.github.micheanl.rendermesh.animation.Joint
import io.github.micheanl.rendermesh.animation.MaterialAnimation
import io.github.micheanl.rendermesh.animation.MorphWeights
import io.github.micheanl.rendermesh.animation.Pose
import io.github.micheanl.rendermesh.geometry.DynamicSurface
import io.github.micheanl.rendermesh.material.Material

@ModelDsl
class ModelState internal constructor(private val model: Model, val surface: DynamicSurface?) {
    internal val slots = model.slots
    val pose = model.skeleton?.let(::Pose)
    val morphs = if (model.morphs.isEmpty()) null else MorphWeights(model.morphNames, model.expressionNames, slots)
    val animations = model.animations
    internal val materials = if (animations.any { it.materialCount != 0 }) MaterialAnimation(model) else null
    private val sampler by lazy(LazyThreadSafetyMode.NONE) { AnimationSampler() }
    private val clips = model.clipNames

    init {
        require(surface == null || surface.vertexCount == model.mesh.vertexCount) { "Surface vertex count mismatch" }
    }

    internal fun belongsTo(model: Model) = slots === model.slots

    @PublishedApi
    internal fun jointIndex(slot: Slot<Joint>): Int = slots.joint(slot)

    inline fun expressions(configure: ExpressionWeights.() -> Unit) {
        checkNotNull(morphs) { "Model has no morph targets" }.expressions(configure)
    }

    fun expression(name: String, amount: Float) = expressions { this[name] = amount }

    @JvmOverloads
    fun animate(index: Int, seconds: Float, loop: Boolean = animations[index].loop) {
        animations[index].sample(this, seconds, loop, sampler)
    }

    fun animate(name: String, seconds: Float) {
        animate(clips.requireIndex(name), seconds)
    }

    fun animate(name: String, seconds: Float, loop: Boolean) {
        animate(clips.requireIndex(name), seconds, loop)
    }

    fun material(part: Int): Material = (materials?.parts ?: model.parts)[part].material

    fun reset() {
        materials?.reset()
        pose?.reset()
        morphs?.reset()
    }
}
