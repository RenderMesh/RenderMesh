package io.github.micheanl.rendermesh.preview.playback

import io.github.micheanl.rendermesh.animation.Pose
import io.github.micheanl.rendermesh.preview.physics.JointVector
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import org.joml.Matrix4f

@Serializable
internal data class BonePose(
    val position: JointVector = JointVector(0f, 0f, 0f),
    val rotation: JointVector = JointVector(0f, 0f, 0f),
    val scale: JointVector = JointVector(1f, 1f, 1f),
) {
    init {
        require(position.within(-30_000_000f, 30_000_000f))
        require(rotation.within(-3_600_000f, 3_600_000f))
        require(scale.within(.001f, 1_000_000f))
    }

    @Transient
    val transform = Matrix4f().translation(position.x, position.y, position.z)
        .rotateYXZ(radians(rotation.y), radians(rotation.x), radians(rotation.z))
        .scale(scale.x, scale.y, scale.z)

    private fun radians(degrees: Float) = Math.toRadians(degrees.toDouble()).toFloat()
    private fun JointVector.within(min: Float, max: Float) = x in min..max && y in min..max && z in min..max
}

internal fun Pose.applyBones(bones: Map<Int, BonePose>) {
    for ((index, override) in bones) {
        if (index in skeleton.joints.indices) set(index, override.transform)
    }
}
