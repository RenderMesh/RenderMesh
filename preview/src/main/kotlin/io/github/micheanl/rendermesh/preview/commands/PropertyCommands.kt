package io.github.micheanl.rendermesh.preview.commands

import io.github.micheanl.rendermesh.Model
import io.github.micheanl.rendermesh.preview.editor.EditorScreen
import io.github.micheanl.rendermesh.preview.library.AssetKind
import io.github.micheanl.rendermesh.preview.material.MaterialGraph
import io.github.micheanl.rendermesh.preview.material.MaterialGraphs
import io.github.micheanl.rendermesh.preview.material.Port
import io.github.micheanl.rendermesh.preview.scene.Placement
import io.github.micheanl.rendermesh.preview.ui.tr
import java.nio.file.Path

internal fun EditorScreen.imageFile(name: String): String {
    if (name == "off") return ""
    val path = Path.of(name)
    require(name.length <= 4096 && !path.isAbsolute && !path.startsWith("..") && path == path.normalize() &&
        scene.library.type(name) == AssetKind.IMAGE) { tr("special.image", name) }
    scene.library.file(name)
    return name
}

internal val Invocation.objectEdit: Boolean
    get() {
        val op = args.firstOrNull()?.lowercase() ?: return false
        return when (name) {
            "material", "texture" -> true
            "body", "joint", "cloth" -> op !in listOf("list", "info")
            "physics" -> op !in listOf("reset", "step")
            else -> false
        }
    }

internal fun Placement.applyObjectEdit(
    call: Invocation, image: (String) -> String, model: () -> Model,
) {
    val input = CommandArguments(call.args)
    val op = input.op
    when (call.name) {
        "material" -> if (op == "roughness" || op == "metallic") {
            input.count(2)
            val graph = materials.slots[""] ?: MaterialGraph.initial
            val updated = graph.withParameter(input.choice<Port>(0), input.number(1, 0.0, 1.0).toFloat()) ?: input.invalid()
            materials = MaterialGraphs(materials.slots + ("" to updated))
        } else look = input.material(look) { model().variants.names }
        "texture" -> {
            input.count(2)
            val file = image(input.text(1))
            look = when (op) {
                "base" -> look.copy(texture = file)
                "emission" -> look.copy(glow = file, emission = file.isNotEmpty() || look.emission)
                else -> input.invalid()
            }
        }
        "physics", "body", "joint", "cloth" -> {
            val settings = simulation
            val next = when (call.name) {
                "body" -> settings.copy(setup = input.body(settings.setup, model()))
                "joint" -> settings.copy(setup = input.joint(settings.setup, model()))
                "cloth" -> settings.copy(setup = input.cloth(settings.setup, model()))
                else -> input.simulation(settings)
            }
            next.validate()
            simulation = next
        }
        else -> input.invalid()
    }
}
