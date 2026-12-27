package io.github.micheanl.rendermesh.format.collada

import io.github.micheanl.rendermesh.format.collada.KinematicScene.AxisProfile
import io.github.micheanl.rendermesh.format.collada.KinematicScene.Instance
import io.github.micheanl.rendermesh.format.xml.*
import org.w3c.dom.Element

internal class Articulations(root: Element, private val models: Map<String, KinematicModel>) {
    private val systems = root.children("library_articulated_systems").flatMap {
        it.children("articulated_system")
    }.associateBy { it.id() }

    private class Scope(val id: String, val item: Element, val body: Element)

    fun instances(scene: Element): List<Instance> = buildList {
        val path = ArrayList<Scope>()
        fun visit(id: String, body: Element) {
            require(path.size < 128 && path.none { it.id == id }) { "Cyclic articulated system $id" }
            for (item in body.children()) {
                val kind = item.localName
                if (kind != "instance_articulated_system" && kind != "instance_kinematics_model") continue
                val ref = item.ref()
                path.add(Scope(id, item, body))
                if (kind == "instance_kinematics_model") {
                    val model = models.getValue(ref)
                    val sid = item.sid().ifEmpty { ref }
                    val scopes = path.drop(1).map { it.id }
                    add(Instance(sid, item.getAttribute("name"), model, parameters(path),
                        java.util.List.copyOf(scopes), profiles(path, model), "$id/$sid"))
                } else {
                    val system = systems.getValue(ref)
                    visit(ref, requireNotNull(system.child("motion") ?: system.child("kinematics")))
                }
                path.removeLast()
            }
        }
        visit(scene.id(), scene)
    }

    private fun parameters(path: List<Scope>): Map<String, ParameterValue> {
        val scoped = HashMap<String, ParameterValue>()
        val names = LinkedHashMap<String, ParameterValue>()
        for (scope in path) {
            for ((key, value) in scope.item.parameters()) {
                scoped["${scope.id}/$key"] = value
                names.putIfAbsent(key, value)
            }
            for (bind in scope.item.children("bind")) {
                val param = bind.child("param") ?: continue
                val ref = param.ref("ref").ifEmpty { param.textContent.trim() }
                names[bind.getAttribute("symbol")] = ParameterValue.Reference(ref)
            }
        }
        return buildMap {
            for ((key, value) in names) {
                var current: ParameterValue = value
                var depth = 0
                while (current is ParameterValue.Reference) {
                    val next = scoped[current.path] ?: break
                    require(++depth <= scoped.size) { "Cyclic parameter $key" }
                    current = next
                }
                put(key, current)
            }
        }
    }

    private fun profiles(path: List<Scope>, model: KinematicModel): Map<String, AxisProfile> = buildMap {
        val motion = HashMap<String, Element>()
        fun Element.number(name: String) = child(name)?.textContent?.trim()?.toFloatOrNull()?.takeIf(Float::isFinite)
        for (scope in path) {
            val common = scope.body.child("technique_common") ?: continue
            for (info in common.children("axis_info")) {
                val target = info.ref("axis")
                if (scope.body.localName == "motion") {
                    motion[target] = info
                    continue
                }
                if (target.substringBefore('/') != model.id) continue
                val limits = info.child("limits")
                val dynamics = motion["${scope.id}/${info.sid()}"]
                put(target.substringAfter('/'), AxisProfile(
                    info.text("active") !in setOf("0", "false"), info.text("locked") in setOf("1", "true"),
                    limits?.number("min"), limits?.number("max"), dynamics?.number("speed"),
                    dynamics?.number("acceleration"), dynamics?.number("deceleration"), dynamics?.number("jerk"),
                ))
            }
        }
    }
}
