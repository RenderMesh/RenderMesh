package io.github.micheanl.rendermesh.preview.commands

import io.github.micheanl.rendermesh.RenderDSL
import io.github.micheanl.rendermesh.animation.Joint
import io.github.micheanl.rendermesh.animation.Pose
import io.github.micheanl.rendermesh.animation.Skeleton
import io.github.micheanl.rendermesh.dynamics.ModelDynamics
import io.github.micheanl.rendermesh.dynamics.RigidBody
import io.github.micheanl.rendermesh.dynamics.RigidBodyJoint
import io.github.micheanl.rendermesh.material.MaterialVariants
import io.github.micheanl.rendermesh.preview.physics.SimulationSettings
import io.github.micheanl.rendermesh.preview.playback.*
import io.github.micheanl.rendermesh.preview.scene.*
import kotlin.math.abs
import kotlinx.serialization.json.Json
import org.joml.Matrix4f
import org.joml.Vector3f

private fun arguments(line: String) = CommandArguments(parseCommands("edit $line").single().args)

private fun reject(action: () -> Unit) {
    check(runCatching(action).exceptionOrNull() is IllegalArgumentException)
}

internal fun propertyCommandChecks() {
    val names = MaterialVariants(listOf("Red", "Sky Blue")).names
    val default = Appearance()
    check(default.variantIndex(MaterialVariants.EMPTY.names) == -1)
    check(default.variantIndex(names) == -1)
    check(default.copy(variant = "missing").variantIndex(names) == -1)
    for ((i, name) in names.withIndex()) check(default.copy(variant = name).variantIndex(names) == i)
    materialCommands()
    legacyPlacement()
    physicsCommands()
    LightingOptions(bloom = 150).validate()
    reject { LightingOptions(bloom = 151).validate() }
}

private fun materialCommands() {
    val appearance = arguments("channel sheen off").material(Appearance()) { emptyList() }
    check(!appearance[Channel.SHEEN])
    check(arguments("variant 'Sky Blue'").material(appearance) { listOf("Sky Blue") }.variant == "Sky Blue")
    reject { arguments("variant missing").material(appearance) { emptyList() } }
}

private fun legacyPlacement() {
    val saved = """
        {
          "id": 1, "animation": 2, "speed": 0.5, "morph": 3, "weight": 0.75,
          "motion": {"markers":{"12":"Contact"},"channels":{"0":[{"frame":0,"value":1.0},{"frame":20,"value":11.0}]}},
          "bones": {"1":{"position":{"x":1.0,"y":2.0,"z":3.0},"rotation":{"x":0.0,"y":0.0,"z":90.0}}},
          "materials": {"slots":{"":{"nodes":[
            {"id":2,"type":"VALUE","x":0,"y":0,"value":0.625},
            {"id":3,"type":"BSDF","x":20,"y":0},
            {"id":4,"type":"OUTPUT","x":40,"y":0}
          ],"wires":[{"source":2,"target":3,"port":"ROUGHNESS"},{"source":3,"target":4,"port":"SURFACE"}]}}}
        }
    """
    val original = Json.decodeFromString<Placement>(saved)
    val edit = SceneEdit(listOf(original), listOf(1L))
    val processor = SceneCommands(10, false, image = { it }) { _, _ -> error("unexpected add") }
    reject { processor.execute(edit, parseCommands("material roughness 0.8")) }
    processor.execute(edit, parseCommands("texture emission glow.png; physics gravity -5; move y 3"))
    val item = Json.decodeFromString<Placement>(Json.encodeToString(checkNotNull(edit[1])))
    check(item.look.glow == "glow.png" && item.simulation.gravity == -5.0 && item.y == 3.0)
    check(item.materials == original.materials && item.materials.patches.getValue("").roughness == .625f)
    check(item.animation == 2 && item.speed == .5 && item.morph == 3 && item.weight == .75f)
    check(item.motion == original.motion && item.motion.markers[12] == "Contact" && item.axisValue(0, 10) == 6.0)
    check(item.bones == original.bones)
    val pose = Pose(Skeleton(listOf(Joint("Root", -1, 0f, 0f, 0f), Joint("Arm", 0, 0f, 0f, 0f))))
    repeat(3) { pose.applyBones(item.bones) }
    val transform = pose.jointTransform(1, Matrix4f())
    check(transform.m30() == 1f && transform.m31() == 2f && transform.m32() == 3f)
    check(abs(transform.m01() - 1f) < 1e-5f && pose.jointTransform(0, Matrix4f()) == Matrix4f())
}

private fun physicsCommands() {
    val zero = Vector3f()
    val body = RigidBody("Box", -1, 0, 0, RigidBody.Shape.BOX, Vector3f(1f), zero, zero,
        1f, .5f, .5f, 0f, 0f, RigidBody.Mode.DYNAMIC)
    val joint = RigidBodyJoint("Door", RigidBodyJoint.Type.HINGE, -1, 0, zero, zero, zero, zero, zero, zero, zero, zero)
    RenderDSL.model {
        triangle(vertex(0f, 0f, 0f), vertex(1f, 0f, 0f), vertex(0f, 1f, 0f))
        dynamics = ModelDynamics(listOf(body), listOf(joint))
    }.use { model ->
        val settings = arguments("wind 1 2 -3").simulation(SimulationSettings())
        check(settings.windZ == -3.0)
        reject { arguments("speed 0").simulation(settings) }
        val rigid = arguments("Box mass 4").body(settings.setup, model)
        val hinge = arguments("Door max-angle z 90").joint(rigid, model)
        val updated = hinge.dynamics(model)
        check(updated.bodies.single().mass == 4f)
        check(abs(updated.joints.single().maxAngle.z() - Math.PI / 2) < 1e-6)
        reject { arguments("Door max-angle x 90").joint(rigid, model) }
        val cloth = arguments("add 1 top").cloth(hinge, model)
        check(cloth.patches(model).single().pins.contentEquals(intArrayOf(2)))
        val changed = arguments("1 iterations 8").cloth(cloth, model)
        check(changed.patches(model).single().iterations == 8)
        reject { arguments("add 1 top").cloth(cloth, model) }
        reject { arguments("1 pin front").cloth(cloth, model) }
        check(arguments("1 remove").cloth(changed, model) == hinge)
    }
}
