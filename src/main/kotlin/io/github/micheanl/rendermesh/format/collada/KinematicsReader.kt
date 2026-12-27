package io.github.micheanl.rendermesh.format.collada

import io.github.micheanl.rendermesh.ModelBuilder
import io.github.micheanl.rendermesh.format.collada.KinematicJoint.Axis
import io.github.micheanl.rendermesh.format.collada.KinematicJoint.Motion
import io.github.micheanl.rendermesh.format.collada.KinematicModel.*
import io.github.micheanl.rendermesh.format.xml.*
import io.github.micheanl.rendermesh.io.ImportIssue
import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.joml.Vector3f
import org.w3c.dom.Element

private fun Element.joints(): Map<String, KinematicJoint> = buildMap {
    for (item in children("joint")) {
        val axes = buildList {
            for (primitive in item.children()) {
                val motion = when (primitive.localName) {
                    "revolute" -> Motion.REVOLUTE
                    "prismatic" -> Motion.PRISMATIC
                    else -> continue
                }
                val direction = primitive.text("axis").floats()
                require(direction.size == 3)
                val axis = Vector3f(direction[0], direction[1], direction[2])
                if (axis.lengthSquared() > 0f) axis.normalize()
                val limits = primitive.child("limits")
                fun limit(key: String) = limits?.child(key)?.textContent?.trim()?.toFloat()
                add(Axis(primitive.sid(), motion, axis, limit("min"), limit("max")))
            }
        }
        val id = item.id().ifEmpty { item.sid() }
        require(id.isNotEmpty() && axes.isNotEmpty())
        require(put(id, KinematicJoint(id, item.getAttribute("name"), item.sid(), axes)) == null) { "Duplicate joint $id" }
    }
}

private fun Element.placement(): Matrix4fc {
    val result = Matrix4f()
    val scratch = Matrix4f()
    for (item in children()) {
        when (item.localName) {
            "rotate", "translate", "matrix", "scale" -> {
                val transform = ColladaTransform(item)
                transform.apply(result, transform.values, scratch)
            }
        }
    }
    return result.also { require(it.isFinite && it.isAffine) }
}

private class LinkTree(
    private val id: String, private val joints: Map<String, Joint>, private val mesh: ModelBuilder,
) {
    val links = ArrayList<Link>()
    private val starts = LinkedHashMap<Joint, Endpoint>()
    private val ends = HashMap<Joint, Endpoint>()

    fun read(root: Element) {
        for (link in root.children("link")) visit(link, -1, null, Matrix4f(), 0)
    }

    private fun visit(node: Element, parent: Int, joint: Joint?, attachment: Matrix4fc, depth: Int) {
        require(depth < 256) { "Excessive kinematic link depth" }
        val index = links.size
        links.add(Link(node.sid(), node.getAttribute("name"), parent, joint, attachment, node.placement()))
        for (child in node.children()) {
            val kind = child.localName
            if (kind != "attachment_full" && kind != "attachment_start" && kind != "attachment_end") continue
            val reference = child.ref("joint")
            val scope = reference.substringBeforeLast('/', "")
            val key = reference.substringAfterLast('/')
            val binding = requireNotNull(joints[key]) { "Missing joint $reference" }
            if (scope.isNotEmpty() && scope != id) {
                require(scope.filter(Char::isLetterOrDigit) == id.filter(Char::isLetterOrDigit)) { "Unresolved joint $reference" }
                mesh.report(ImportIssue.Kind.REPAIRED, "Resolved attachment $reference within $id")
            }
            val frame = child.placement()
            when (kind) {
                "attachment_full" -> visit(child.children("link").single(), index, binding, frame, depth + 1)
                "attachment_start" -> require(starts.put(binding, Endpoint(index, frame)) == null)
                "attachment_end" -> require(ends.put(binding, Endpoint(index, frame)) == null)
            }
        }
    }

    fun closures(): List<Closure> {
        require(starts.keys == ends.keys) { "Unpaired kinematic attachment in $id" }
        return starts.map { (joint, start) -> Closure(joint, start, ends.getValue(joint)) }
    }
}

private fun Element.mechanism(
    library: Map<String, KinematicJoint>, formulas: Map<String, Formula>, inherited: AssetInfo?, mesh: ModelBuilder,
): KinematicModel {
    val body = requireNotNull(child("technique_common"))
    val definitions = body.joints()
    val bindings = buildMap {
        var next = 0
        fun bind(sid: String, name: String, joint: KinematicJoint) {
            require(sid.isNotBlank() && put(sid, Joint(sid, name, joint, next)) == null) { "Duplicate joint instance $sid" }
            next = Math.addExact(next, joint.axes.size)
        }
        for (item in body.children("instance_joint")) {
            val ref = item.ref()
            val joint = definitions[ref] ?: library.getValue(ref)
            bind(item.sid().ifEmpty { ref }, item.getAttribute("name"), joint)
        }
        for (joint in definitions.values) {
            if (joint.sid.isNotEmpty() && joint.sid !in this) bind(joint.sid, joint.name, joint)
        }
    }
    val tree = LinkTree(id(), bindings, mesh)
    tree.read(body)
    val local = body.formulas()
    val instances = body.children("instance_formula").map {
        val ref = it.ref()
        val formula = local[ref] ?: formulas.getValue(ref)
        FormulaInstance(it.sid(), it.getAttribute("name"), formula, it.parameters("setparam"))
    }.toList()
    require(tree.links.isNotEmpty() || definitions.isNotEmpty() || bindings.isNotEmpty() ||
        local.isNotEmpty() || instances.isNotEmpty()) { "Empty kinematics model ${id()}" }
    val asset = assetInfo(inherited)
    val base = (asset ?: inherited).basis()
    return KinematicModel(
        id(), getAttribute("name"), asset, base, definitions, bindings, java.util.List.copyOf(tree.links),
        java.util.List.copyOf(tree.closures()), local, java.util.List.copyOf(instances), body.parameters(),
    )
}

internal fun ModelBuilder.kinematics(root: Element, formulas: Map<String, Formula>, asset: AssetInfo?): Kinematics {
    if (root.child("library_joints") == null && root.child("library_kinematics_models") == null &&
        root.child("library_kinematics_scenes") == null) return Kinematics.EMPTY
    val joints = buildMap {
        for (library in root.children("library_joints")) putAll(library.joints())
    }
    val models = buildMap {
        for (library in root.children("library_kinematics_models")) {
            val inherited = library.assetInfo(asset) ?: asset
            for (model in library.children("kinematics_model")) {
                val mechanism = model.mechanism(joints, formulas, inherited, this@kinematics)
                require(put(model.id(), mechanism) == null) { "Duplicate kinematic model ${model.id()}" }
            }
        }
    }
    val assemblies = Articulations(root, models)
    val scenes = buildMap {
        for (library in root.children("library_kinematics_scenes")) {
            for (scene in library.children("kinematics_scene")) {
                val instances = assemblies.instances(scene)
                require(instances.isNotEmpty()) { "Empty kinematic scene ${scene.id()}" }
                val decoded = KinematicScene(scene.id(), scene.getAttribute("name"), scene.assetInfo(asset), instances)
                require(put(scene.id(), decoded) == null) { "Duplicate kinematic scene ${scene.id()}" }
            }
        }
    }
    val active = root.child("scene")?.children("instance_kinematics_scene")?.map { scenes.getValue(it.ref()) }.orEmpty()
    return Kinematics(joints, models, scenes, java.util.List.copyOf(active.toList()))
}
