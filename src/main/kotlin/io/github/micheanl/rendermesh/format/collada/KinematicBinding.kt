package io.github.micheanl.rendermesh.format.collada

import io.github.micheanl.rendermesh.ModelDsl
import io.github.micheanl.rendermesh.Slot
import io.github.micheanl.rendermesh.animation.Joint
import io.github.micheanl.rendermesh.animation.Pose
import io.github.micheanl.rendermesh.format.collada.KinematicJoint.Axis
import org.joml.Matrix4f

class KinematicBinding internal constructor(
    val scene: KinematicScene,
    val instance: KinematicScene.Instance,
    val root: String,
    val targets: List<Target>,
    internal val drivers: List<Driver>,
) {
    class Target internal constructor(
        val path: String, val slot: Slot<Axis>, val joint: Int, val initial: Float,
        val profile: KinematicScene.AxisProfile?,
    )

    internal interface Driver {
        val index: Int
        val joint: Joint
        fun write(values: FloatArray, pose: Pose, out: Matrix4f)
    }

    fun newPose() = KinematicPose(instance.model, this)

    inline fun pose(configure: @ModelDsl KinematicPose.() -> Unit) = newPose().apply(configure)
}
