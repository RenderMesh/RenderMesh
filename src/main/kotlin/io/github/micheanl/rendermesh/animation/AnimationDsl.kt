package io.github.micheanl.rendermesh.animation

import io.github.micheanl.rendermesh.ModelState
import kotlin.time.Duration
import org.joml.Quaternionfc
import org.joml.Vector3fc

fun JointAnimation.translation(curve: Curve<Vector3fc>) {
    translation = curve.keys
}

fun JointAnimation.rotation(curve: Curve<Quaternionfc>) {
    rotation = curve.keys
}

fun JointAnimation.rotationDegrees(curve: Curve<Vector3fc>) {
    rotationDegrees = curve.keys
}

fun JointAnimation.scale(curve: Curve<Vector3fc>) {
    scale = curve.keys
}

inline fun JointAnimation.translation(
    interpolation: Interpolation = Interpolation.LINEAR, configure: CurveBuilder<Vector3fc>.() -> Unit,
) = translation(curve(CurveType.Vector, interpolation, configure))

inline fun JointAnimation.rotation(
    interpolation: Interpolation = Interpolation.LINEAR, configure: CurveBuilder<Quaternionfc>.() -> Unit,
) = rotation(curve(CurveType.Rotation, interpolation, configure))

inline fun JointAnimation.rotationDegrees(
    interpolation: Interpolation = Interpolation.LINEAR, configure: CurveBuilder<Vector3fc>.() -> Unit,
) = rotationDegrees(curve(CurveType.Vector, interpolation, configure))

inline fun JointAnimation.scale(
    interpolation: Interpolation = Interpolation.LINEAR, configure: CurveBuilder<Vector3fc>.() -> Unit,
) = scale(curve(CurveType.Vector, interpolation, configure))

fun AnimationBuilder.weight(index: Int, curve: Curve<Float>) = weights(index, curve.keys)

fun AnimationBuilder.weight(name: String, curve: Curve<Float>) = weight(morphIndex(name), curve)

inline fun AnimationBuilder.weight(
    index: Int, interpolation: Interpolation = Interpolation.LINEAR, configure: CurveBuilder<Float>.() -> Unit,
) = weight(index, curve(CurveType.Scalar, interpolation, configure))

inline fun AnimationBuilder.weight(
    name: String, interpolation: Interpolation = Interpolation.LINEAR, configure: CurveBuilder<Float>.() -> Unit,
) = weight(name, curve(CurveType.Scalar, interpolation, configure))

fun AnimationBuilder.duration(time: Duration) {
    duration = time.secondsFloat()
}

fun ModelState.animate(name: String, time: Duration) = animate(name, time.secondsFloat())

fun ModelState.animate(name: String, time: Duration, loop: Boolean) = animate(name, time.secondsFloat(), loop)

fun ModelState.animate(index: Int, time: Duration, loop: Boolean = animations[index].loop) =
    animate(index, time.secondsFloat(), loop)
