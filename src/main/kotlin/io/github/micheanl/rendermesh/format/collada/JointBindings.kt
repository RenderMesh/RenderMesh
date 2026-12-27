package io.github.micheanl.rendermesh.format.collada

import io.github.micheanl.rendermesh.ModelBuilder
import io.github.micheanl.rendermesh.animation.Joint
import io.github.micheanl.rendermesh.animation.Pose
import io.github.micheanl.rendermesh.format.collada.KinematicBinding.Target
import io.github.micheanl.rendermesh.format.collada.KinematicJoint.Motion
import io.github.micheanl.rendermesh.format.collada.KinematicScene.Instance
import io.github.micheanl.rendermesh.format.xml.*
import io.github.micheanl.rendermesh.io.ImportIssue
import org.joml.Matrix4f
import org.joml.Vector3f
import org.w3c.dom.Element

private class VisualJoint(
    node: ColladaNode, override val joint: Joint, model: KinematicModel, targets: Map<ColladaTransform, Target>,
) : KinematicBinding.Driver {
    override val index = node.joint
    private val prefix = Matrix4f()
    private val operations: List<MotionStep>

    init {
        val scratch = Matrix4f()
        val rest = Matrix4f()
        var segment = prefix
        operations = buildList {
            for (transform in node.transforms) {
                transform.apply(rest, transform.values, scratch)
                val target = targets[transform]
                if (target == null) {
                    transform.apply(segment, transform.values, scratch)
                } else {
                    val slot = model.index(target.slot)
                    val axis = model.axes[slot]
                    val direction = Vector3f(axis.direction)
                    val v = transform.values
                    require(transform.type == "rotate" || transform.type == "translate") {
                        "Unsupported axis target ${target.path}"
                    }
                    if (axis.motion == Motion.REVOLUTE && transform.type == "rotate" &&
                        (v[0] != 0f || v[1] != 0f || v[2] != 0f)) direction.set(v[0], v[1], v[2]).normalize()
                    segment = Matrix4f()
                    add(MotionStep(slot, axis.motion, direction, segment))
                }
            }
        }
        rest.invertAffine().mulAffine(prefix, prefix)
        require(prefix.isFinite)
    }

    private class MotionStep(val slot: Int, val kind: Motion, val direction: Vector3f, val after: Matrix4f)

    override fun write(values: FloatArray, pose: Pose, out: Matrix4f) {
        out.set(prefix)
        for (i in operations.indices) {
            val step = operations[i]
            val amount = values[step.slot]
            val d = step.direction
            if (amount != 0f) when (step.kind) {
                Motion.REVOLUTE -> out.rotate(Math.toRadians(amount.toDouble()).toFloat(), d)
                Motion.PRISMATIC -> out.translate(d.x * amount, d.y * amount, d.z * amount)
            }
            out.mulAffine(step.after)
        }
        pose.set(index, out)
    }
}

private fun Instance.reference(source: Element): String? {
    val direct = source.text("SIDREF")
    if (direct.isNotBlank()) return direct
    val key = source.text("param")
    return (parameters[key] as? ParameterValue.Reference)?.path
}

private fun Instance.value(source: Element?): Float {
    source ?: return 0f
    val key = source.text("param")
    if (key.isEmpty()) return source.text("float").ifEmpty { "0" }.toFloat()
    return when (val value = parameters[key]) {
        is ParameterValue.Real -> value.value.toFloat()
        is ParameterValue.Integer -> value.value.toFloat()
        else -> error("Missing numeric parameter $key")
    }
}

private fun ColladaNode.matches(name: String) = source.id() == name || source.sid() == name

private fun ColladaNode.matches(path: List<String>): Boolean {
    var node: ColladaNode? = this
    for (i in path.indices.reversed()) {
        if (node == null || !node.matches(path[i])) return false
        node = node.parent
    }
    return true
}

private fun ModelBuilder.driverNode(nodes: List<ColladaNode>, target: String): ColladaNode {
    val path = target.substringBeforeLast('/').split('/')
    val name = target.substringAfterLast('/')
    val candidates = nodes.filter { it.matches(path.last()) && it.transforms.any { t -> t.name == name } }
    candidates.singleOrNull { it.matches(path) }?.let { return it }
    val node = requireNotNull(candidates.singleOrNull()) { "Missing or ambiguous axis target $target" }
    report(ImportIssue.Kind.REPAIRED, "Matched axis target $target by its unique node and transform")
    return node
}

private fun ModelBuilder.binding(
    element: Element, scene: KinematicScene, instance: Instance, nodes: List<ColladaNode>, rig: ColladaRig,
): KinematicBinding? {
    val model = instance.model
    val root = element.children("bind_kinematics_model").firstOrNull {
        val ref = instance.reference(it)
        ref == instance.path || ref == instance.sid || ref == model.id
    }?.getAttribute("node").orEmpty()
    val operations = LinkedHashMap<ColladaNode, MutableMap<ColladaTransform, Target>>()
    for (item in element.children("bind_joint_axis")) {
        val reference = instance.reference(requireNotNull(item.child("axis"))) ?: continue
        val path = when {
            reference.startsWith(instance.path + "/") -> reference.substring(instance.path.length + 1)
            reference.startsWith(model.id + "/") -> reference.substring(model.id.length + 1)
            else -> continue
        }
        val target = item.getAttribute("target")
        val node = driverNode(nodes, target)
        val transform = node.transforms.single { it.name == target.substringAfterLast('/') }
        val initial = instance.value(item.child("value"))
        val axis = Target(target, model.axis(path), rig.register(node), initial, instance.profiles[path])
        val bindings = operations.getOrPut(node) { LinkedHashMap() }
        require(bindings.put(transform, axis) == null) { "Duplicate axis target $target" }
    }
    if (operations.isEmpty()) return null
    val drivers = operations.map { (node, entries) -> VisualJoint(node, rig.joints[node.joint], model, entries) }
    val targets = operations.values.flatMap { it.values }
    return KinematicBinding(scene, instance, root, java.util.List.copyOf(targets), java.util.List.copyOf(drivers))
}

internal fun ModelBuilder.bindJoints(
    source: Kinematics, root: Element, nodes: List<ColladaNode>, rig: ColladaRig,
): Kinematics {
    if (source.active.isEmpty()) return source
    val bindings = buildList {
        for (element in requireNotNull(root.child("scene")).children("instance_kinematics_scene")) {
            val scene = source.scenes.getValue(element.ref())
            var resolved = 0
            for (instance in scene.instances) {
                val binding = binding(element, scene, instance, nodes, rig) ?: continue
                resolved += binding.targets.size
                add(binding)
            }
            require(resolved == element.children("bind_joint_axis").count()) { "Unresolved or ambiguous kinematic axis binding" }
        }
    }
    return Kinematics(source.joints, source.models, source.scenes, source.active, bindings)
}
