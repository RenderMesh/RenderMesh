package io.github.micheanl.rendermesh.preview.physics

import io.github.micheanl.rendermesh.dynamics.RigidBodyJoint
import io.github.micheanl.rendermesh.dynamics.RigidBodyJoint.Type
import io.github.micheanl.rendermesh.preview.ui.*
import io.github.micheanl.rendermesh.preview.ui.panels.Inspector
import kotlinx.serialization.Serializable
import org.joml.Vector3f
import org.joml.Vector3fc

@Serializable
internal data class JointVector(val x: Float, val y: Float, val z: Float) {
    constructor(v: Vector3fc) : this(v.x(), v.y(), v.z())

    init {
        require(x.isFinite() && y.isFinite() && z.isFinite())
    }

    fun vector() = Vector3f(x, y, z)

    fun with(axis: Int, value: Float) = when (axis) {
        0 -> copy(x = value)
        1 -> copy(y = value)
        else -> copy(z = value)
    }
}

@Serializable
internal data class JointProperties(
    val minTravel: JointVector, val maxTravel: JointVector, val minAngle: JointVector,
    val maxAngle: JointVector, val linearSpring: JointVector, val angularSpring: JointVector,
    val enabled: Boolean = true,
) {
    constructor(joint: RigidBodyJoint) : this(
        JointVector(joint.minTravel), JointVector(joint.maxTravel), JointVector(joint.minAngle),
        JointVector(joint.maxAngle), JointVector(joint.linearSpring), JointVector(joint.angularSpring),
    )

    fun apply(joint: RigidBodyJoint) = RigidBodyJoint(
        joint.name, joint.type, joint.first, joint.second, joint.position, joint.rotation,
        minTravel.vector(), maxTravel.vector(), minAngle.vector(), maxAngle.vector(),
        linearSpring.vector(), angularSpring.vector(),
    )
}

internal fun Inspector.jointControls(
    joints: List<RigidBodyJoint>, setup: SimulationSetup, bodyName: (Int) -> String, save: (SimulationSetup) -> Unit,
) {
    if (joints.isEmpty()) return
    section("physics.joints") {
        val i = screen.jointIndex.coerceIn(joints.indices)
        val joint = joints[i]
        val title = tr("joint.select")
        val box = labeled(title)
        fun name(index: Int) = joints[index].name.ifBlank { tr("joint.index", index + 1) }
        c.dropdown("rigid.joint", box, name(i), title) {
            screen.menu(box, title, i, searchable = true) {
                for (index in joints.indices) add(Popup.Entry(name(index)) {
                    screen.jointIndex = index
                })
            }
        }
        val params = setup.joints[i] ?: JointProperties(joint)
        fun apply(next: JointProperties) = save(setup.copy(joints = setup.joints + (i to next)))
        check(tr("joint.enabled"), params.enabled) { apply(params.copy(enabled = it)) }
        info(tr("joint.type"), tr("joint." + joint.type.name.lowercase()))
        info(tr("joint.first"), bodyName(joint.first))
        info(tr("joint.second"), bodyName(joint.second))
        if (params.enabled) {
            val travel = when (joint.type) {
                Type.SPRING, Type.GENERIC -> 0..2
                Type.SLIDER -> 0..0
                else -> IntRange.EMPTY
            }
            val angles = when (joint.type) {
                Type.SPRING, Type.GENERIC, Type.CONE -> 0..2
                Type.HINGE -> 2..2
                Type.SLIDER -> 0..0
                Type.POINT -> IntRange.EMPTY
            }
            if (!travel.isEmpty()) {
                axes("min_travel", params.minTravel, travel) { apply(params.copy(minTravel = it)) }
                axes("max_travel", params.maxTravel, travel) { apply(params.copy(maxTravel = it)) }
            }
            if (!angles.isEmpty()) {
                axes("min_angle", params.minAngle, angles, degrees = true) { apply(params.copy(minAngle = it)) }
                axes("max_angle", params.maxAngle, angles, degrees = true) { apply(params.copy(maxAngle = it)) }
            }
            if (joint.type == Type.SPRING) {
                axes("linear", params.linearSpring, travel, positive = true) { apply(params.copy(linearSpring = it)) }
                axes("angular", params.angularSpring, angles, positive = true) { apply(params.copy(angularSpring = it)) }
            }
        }
        action(tr("joint.restore"), i in setup.joints) { save(setup.copy(joints = setup.joints - i)) }
    }
}

private fun Inspector.axes(
    id: String, vector: JointVector, range: IntRange, degrees: Boolean = false, positive: Boolean = false,
    set: (JointVector) -> Unit,
) {
    val suffix = if (degrees) "°" else ""
    vector(tr("joint.$id"), suffix, range, value = { axis ->
        val raw = when (axis) {
            0 -> vector.x
            1 -> vector.y
            else -> vector.z
        }.toDouble()
        if (degrees) Math.toDegrees(raw) else raw
    }) { axis, amount, field ->
        numeric("joint.$id.$axis", "XYZ"[axis].toString(), amount, if (degrees) .5 else .01,
            suffix, field, theme.axisLabel) { input ->
            val value = if (degrees) Math.toRadians(input) else input
            val next = if (positive) value.coerceAtLeast(0.0) else value
            if (next.toFloat().isFinite()) set(vector.with(axis, next.toFloat()))
        }
    }
}
