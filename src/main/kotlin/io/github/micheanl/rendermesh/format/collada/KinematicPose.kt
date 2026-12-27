package io.github.micheanl.rendermesh.format.collada

import io.github.micheanl.rendermesh.ModelState
import io.github.micheanl.rendermesh.Slot
import io.github.micheanl.rendermesh.format.collada.KinematicJoint.Axis
import io.github.micheanl.rendermesh.format.collada.KinematicJoint.Motion
import org.joml.Matrix4f

class KinematicPose internal constructor(val model: KinematicModel, val binding: KinematicBinding? = null) {
    private val values = FloatArray(model.axes.size) { model.axes[it].clamp(0f) }
    private val frames = Array(model.links.size) { Matrix4f() }
    private val scratch = Matrix4f()
    private var dirty = true
    private val profiles = binding?.let { arrayOfNulls<KinematicScene.AxisProfile>(model.axes.size) }

    init {
        if (binding != null && profiles != null) {
            for (target in binding.targets) {
                val i = model.index(target.slot)
                profiles[i] = target.profile
                values[i] = constrained(i, target.initial)
            }
        }
    }

    private fun constrained(index: Int, value: Float): Float {
        val axis = model.axes[index]
        val profile = profiles?.get(index) ?: return axis.clamp(value)
        val min = profile.minimum ?: Float.NEGATIVE_INFINITY
        val max = profile.maximum ?: Float.POSITIVE_INFINITY
        return axis.clamp(value.coerceIn(min, max))
    }

    operator fun get(slot: Slot<Axis>): Float = values[model.index(slot)]

    operator fun set(slot: Slot<Axis>, value: Float) {
        val index = model.index(slot)
        val profile = profiles?.get(index)
        if (profile != null && (profile.locked || !profile.active)) return
        val next = constrained(index, value)
        if (values[index] == next) return
        values[index] = next
        dirty = true
    }

    operator fun get(path: String) = get(model.axis(path))

    operator fun set(path: String, value: Float) = set(model.axis(path), value)

    fun applyTo(state: ModelState) {
        val drivers = requireNotNull(binding) { "Pose has no visual binding" }.drivers
        val pose = requireNotNull(state.pose) { "Model has no skeleton" }
        val joints = pose.skeleton.joints
        require(drivers.all { joints.getOrNull(it.index) === it.joint }) { "Binding belongs to a different skeleton" }
        for (driver in drivers) driver.write(values, pose, scratch)
    }

    fun transform(link: Int, out: Matrix4f): Matrix4f {
        update()
        return out.set(frames[link])
    }

    fun closureDelta(index: Int, out: Matrix4f): Matrix4f {
        update()
        val closure = model.closures[index]
        val a = closure.start
        val b = closure.end
        scratch.set(frames[a.link]).mulAffine(a.frame)
        scratch.move(closure.joint)
        return out.set(frames[b.link]).mulAffine(b.frame).invertAffine().mulAffine(scratch)
    }

    private fun update() {
        if (!dirty) return
        for (i in frames.indices) {
            val link = model.links[i]
            val parent = if (link.parent < 0) model.base else frames[link.parent]
            val frame = frames[i].set(parent).mulAffine(link.attachment)
            if (link.joint != null) frame.move(link.joint)
            frame.mulAffine(link.local)
        }
        dirty = false
    }

    private fun Matrix4f.move(joint: KinematicModel.Joint) {
        val axes = joint.definition.axes
        for (i in axes.indices) {
            val axis = axes[i]
            val v = values[joint.firstAxis + i]
            if (v == 0f) continue
            val d = axis.direction
            when (axis.motion) {
                Motion.REVOLUTE -> rotate(Math.toRadians(v.toDouble()).toFloat(), d)
                Motion.PRISMATIC -> translate(d.x() * v, d.y() * v, d.z() * v)
            }
        }
    }
}
