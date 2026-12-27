package io.github.micheanl.rendermesh.format.collada

import io.github.micheanl.rendermesh.ModelDsl
import io.github.micheanl.rendermesh.Slot
import io.github.micheanl.rendermesh.allocateSlots
import io.github.micheanl.rendermesh.format.collada.KinematicJoint.Axis
import org.joml.Matrix4fc
import org.joml.Vector3fc

class KinematicJoint internal constructor(
    val id: String, val name: String, val sid: String, val axes: List<Axis>,
) {
    enum class Motion { REVOLUTE, PRISMATIC }

    class Axis internal constructor(
        val sid: String, val motion: Motion, val direction: Vector3fc, val minimum: Float?, val maximum: Float?,
    ) {
        val fixed get() = minimum != null && minimum == maximum

        init {
            require(direction.isFinite && (direction.lengthSquared() > 0 || fixed && minimum == 0f))
            require(minimum == null || minimum.isFinite())
            require(maximum == null || maximum.isFinite())
            require(minimum == null || maximum == null || minimum <= maximum)
        }

        fun clamp(value: Float): Float {
            require(value.isFinite())
            return value.coerceIn(minimum ?: Float.NEGATIVE_INFINITY, maximum ?: Float.POSITIVE_INFINITY)
        }
    }
}

class KinematicModel internal constructor(
    val id: String,
    val name: String,
    val asset: AssetInfo?,
    val base: Matrix4fc,
    val definitions: Map<String, KinematicJoint>,
    val joints: Map<String, Joint>,
    val links: List<Link>,
    val closures: List<Closure>,
    val formulas: Map<String, Formula>,
    val formulaInstances: List<FormulaInstance>,
    val parameters: Map<String, ParameterValue>,
) {
    class Joint internal constructor(
        val sid: String, val name: String, val definition: KinematicJoint, val firstAxis: Int,
    )

    class Link internal constructor(
        val sid: String, val name: String, val parent: Int, val joint: Joint?,
        val attachment: Matrix4fc, val local: Matrix4fc,
    )

    class Endpoint internal constructor(val link: Int, val frame: Matrix4fc)

    class Closure internal constructor(val joint: Joint, val start: Endpoint, val end: Endpoint)

    val axes: List<Axis> = java.util.List.copyOf(joints.values.flatMap { it.definition.axes })
    private val first = allocateSlots(axes.size.toLong())
    private val slots = buildMap<String, Slot<Axis>> {
        for ((sid, joint) in joints) {
            val axes = joint.definition.axes
            if (axes.size == 1) put(sid, Slot(first + joint.firstAxis))
            axes.forEachIndexed { index, axis ->
                if (axis.sid.isNotBlank()) {
                    require(put("$sid/${axis.sid}", Slot(first + joint.firstAxis + index)) == null) { "Duplicate axis in $sid" }
                }
            }
        }
    }

    fun axis(path: String): Slot<Axis> = slots[path] ?: requireNotNull(slots[path.removePrefix("$id/")]) {
        "Unknown joint axis $path"
    }

    internal fun index(slot: Slot<Axis>) = slot.resolve(first, first + axes.size)

    fun newPose(): KinematicPose = KinematicPose(this)

    inline fun pose(configure: @ModelDsl KinematicPose.() -> Unit): KinematicPose = newPose().apply(configure)
}

class KinematicScene internal constructor(
    val id: String, val name: String, val asset: AssetInfo?, val instances: List<Instance>,
) {
    class Instance internal constructor(
        val sid: String, val name: String, val model: KinematicModel, val parameters: Map<String, ParameterValue>,
        val systems: List<String>, val profiles: Map<String, AxisProfile>, internal val path: String,
    )

    data class AxisProfile(
        val active: Boolean, val locked: Boolean, val minimum: Float?, val maximum: Float?,
        val speed: Float?, val acceleration: Float?, val deceleration: Float?, val jerk: Float?,
    )
}

class Kinematics internal constructor(
    val joints: Map<String, KinematicJoint>,
    val models: Map<String, KinematicModel>,
    val scenes: Map<String, KinematicScene>,
    val active: List<KinematicScene>,
    val bindings: List<KinematicBinding> = emptyList(),
) {
    val isEmpty get() = joints.isEmpty() && models.isEmpty() && scenes.isEmpty()

    internal companion object {
        val EMPTY = Kinematics(emptyMap(), emptyMap(), emptyMap(), emptyList())
    }
}
