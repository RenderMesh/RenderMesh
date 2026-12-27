@file:OptIn(kotlin.contracts.ExperimentalContracts::class)

package io.github.micheanl.rendermesh

import io.github.micheanl.rendermesh.geometry.DynamicSurface
import kotlin.contracts.InvocationKind.EXACTLY_ONCE
import kotlin.contracts.contract
import org.joml.Matrix4f

@DslMarker
@Target(AnnotationTarget.CLASS, AnnotationTarget.TYPE)
@Retention(AnnotationRetention.BINARY)
annotation class ModelDsl

inline fun Model.state(surface: DynamicSurface? = null, configure: ModelState.() -> Unit): ModelState {
    contract { callsInPlace(configure, EXACTLY_ONCE) }
    return newState(surface).apply(configure)
}

inline fun ModelState.joint(index: Int, transform: @ModelDsl Matrix4f.() -> Unit) {
    val pose = checkNotNull(pose) { "Model has no skeleton" }
    pose.set(index, pose.editTransform.identity().apply(transform))
}

inline fun ModelState.joint(name: String, transform: @ModelDsl Matrix4f.() -> Unit) {
    val index = checkNotNull(pose) { "Model has no skeleton" }.skeleton.indexOf(name)
    require(index >= 0) { "Unknown joint: $name" }
    joint(index, transform)
}

inline fun ModelState.bone(role: String, transform: @ModelDsl Matrix4f.() -> Unit) {
    val index = checkNotNull(pose) { "Model has no skeleton" }.skeleton.indexOfRole(role)
    require(index >= 0) { "Unknown bone role: $role" }
    joint(index, transform)
}

fun ModelState.morph(name: String, weight: Float) {
    val weights = checkNotNull(morphs) { "Model has no morph targets" }
    val index = weights.indexOf(name)
    require(index >= 0) { "Unknown morph target: $name" }
    weights[index] = weight
}
