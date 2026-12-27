package io.github.micheanl.rendermesh.preview.commands

import io.github.micheanl.rendermesh.Model
import io.github.micheanl.rendermesh.dynamics.RigidBody
import io.github.micheanl.rendermesh.dynamics.RigidBodyJoint
import io.github.micheanl.rendermesh.geometry.Topology
import io.github.micheanl.rendermesh.preview.physics.*
import io.github.micheanl.rendermesh.preview.scene.*
import io.github.micheanl.rendermesh.preview.ui.tr

internal class CommandArguments(private val args: List<String>) {
    val op get() = word(0)
    fun invalid(): Nothing = throw IllegalArgumentException(tr("special.invalid", args.joinToString(" ")))
    fun count(n: Int, max: Int = n) {
        if (args.size !in n..max) invalid()
    }

    fun text(i: Int) = args.getOrNull(i)?.takeIf { it.isNotBlank() } ?: invalid()
    fun word(i: Int) = text(i).lowercase()
    fun number(i: Int, low: Double, high: Double) = text(i).toDoubleOrNull()?.takeIf { it in low..high } ?: invalid()
    fun integer(i: Int, range: IntRange) = text(i).toIntOrNull()?.takeIf { it in range } ?: invalid()
    fun toggle(i: Int) = when (word(i)) {
        "on" -> true
        "off" -> false
        else -> invalid()
    }

    inline fun <reified T : Enum<T>> choice(i: Int) =
        enumValues<T>().firstOrNull { it.name.equals(text(i), true) } ?: invalid()

    private fun index(i: Int, names: List<String>): Int {
        val name = text(i)
        val n = name.toIntOrNull()
        if (n != null) return if (n in 1..names.size) n - 1 else invalid()
        return names.indices.singleOrNull { names[it] == name } ?: invalid()
    }

    fun simulation(settings: SimulationSettings): SimulationSettings {
        count(if (op == "wind") 4 else if (op == "defaults") 1 else 2)
        return when (op) {
            "wind" -> settings.copy(windX = number(1, -100.0, 100.0), windY = number(2, -100.0, 100.0),
                windZ = number(3, -100.0, 100.0))
            "gravity" -> settings.copy(gravity = number(1, -100.0, 100.0))
            "speed" -> settings.copy(speed = number(1, .05, 4.0))
            "range" -> settings.copy(range = number(1, 1.0, 16.0))
            "blocks" -> settings.copy(blocks = toggle(1))
            "pause" -> settings.copy(paused = toggle(1))
            "rigid" -> settings.copy(setup = settings.setup.copy(rigid = toggle(1)))
            "cloth" -> settings.copy(setup = settings.setup.copy(cloth = toggle(1)))
            "defaults" -> SimulationSettings()
            else -> invalid()
        }
    }

    fun body(setup: SimulationSetup, model: Model): SimulationSetup {
        val bodies = model.dynamics.bodies
        val id = index(0, bodies.map { it.name })
        val body = bodies[id]
        val field = word(1)
        count(if (field == "reset") 2 else 3)
        if (field == "reset") return setup.copy(bodies = setup.bodies - id)
        require(body.mode != RigidBody.Mode.BONE) { tr("physics.kinematic") }
        val old = setup.bodies[id] ?: BodyProperties(body)
        val next = when (field) {
            "mass" -> old.copy(mass = number(2, 0.0, 10000.0).toFloat())
            "friction" -> old.copy(friction = number(2, 0.0, 4.0).toFloat())
            "damping" -> old.copy(damping = number(2, 0.0, 1.0).toFloat())
            "angular" -> old.copy(angular = number(2, 0.0, 1.0).toFloat())
            "bounce" -> old.copy(bounce = number(2, 0.0, 1.0).toFloat())
            else -> invalid()
        }
        return setup.copy(bodies = setup.bodies + (id to next))
    }

    fun joint(setup: SimulationSetup, model: Model): SimulationSetup {
        val joints = model.dynamics.joints
        val id = index(0, joints.map { it.name })
        val field = word(1)
        count(when (field) {
            "reset" -> 2
            "enabled" -> 3
            else -> 4
        })
        if (field == "reset") return setup.copy(joints = setup.joints - id)
        val source = joints[id]
        val old = setup.joints[id] ?: JointProperties(source)
        val next = if (field == "enabled") old.copy(enabled = toggle(2)) else {
            val axis = listOf("x", "y", "z").indexOf(word(2))
            val angle = field.endsWith("angle")
            val spring = field == "linear" || field == "angular"
            val allowed = when (source.type) {
                RigidBodyJoint.Type.SPRING -> true
                RigidBodyJoint.Type.GENERIC -> !spring
                RigidBodyJoint.Type.SLIDER -> !spring && axis == 0
                RigidBodyJoint.Type.HINGE -> angle && axis == 2
                RigidBodyJoint.Type.CONE -> angle
                RigidBodyJoint.Type.POINT -> false
            }
            if (axis < 0 || !allowed) invalid()
            val raw = number(3, if (spring) 0.0 else -1e9, 1e9)
            val v = (if (angle) Math.toRadians(raw) else raw).toFloat()
            when (field) {
                "min-travel" -> old.copy(minTravel = old.minTravel.with(axis, v))
                "max-travel" -> old.copy(maxTravel = old.maxTravel.with(axis, v))
                "min-angle" -> old.copy(minAngle = old.minAngle.with(axis, v))
                "max-angle" -> old.copy(maxAngle = old.maxAngle.with(axis, v))
                "linear" -> old.copy(linearSpring = old.linearSpring.with(axis, v))
                "angular" -> old.copy(angularSpring = old.angularSpring.with(axis, v))
                else -> invalid()
            }
        }
        return setup.copy(joints = setup.joints + (id to next))
    }

    fun cloth(setup: SimulationSetup, model: Model): SimulationSetup {
        val native = model.dynamics.cloth
        if (op == "add") {
            count(2, 4)
            val part = integer(1, 1..model.parts.size) - 1
            if (model.parts[part].topology != Topology.TRIANGLES || native.any { it.material == part } ||
                setup.layers.any { it.part == part }) invalid()
            val edges = PinEdge.available(model, part)
            val edge = if (args.size >= 3) choice<PinEdge>(2) else edges.first()
            if (edge !in edges) invalid()
            val band = if (args.size == 4) number(3, 0.0, .5).toFloat() else .015f
            return setup.copy(cloth = true, layers = setup.layers + FabricLayer(part, edge, band))
        }
        val index = integer(0, 1..native.size + setup.layers.size) - 1
        val layer = setup.layers.getOrNull(index - native.size)
        val id = if (layer == null) index else -layer.part - 1
        val field = word(1)
        count(if (field == "remove" || field == "reset") 2 else 3)
        if (field == "reset") return setup.copy(fabrics = setup.fabrics - id)
        if (field in listOf("remove", "pin", "band")) {
            if (layer == null) invalid()
            if (field == "remove") return setup.copy(layers = setup.layers - layer, fabrics = setup.fabrics - id)
            val next = if (field == "pin") {
                val edge = choice<PinEdge>(2)
                if (edge !in PinEdge.available(model, layer.part)) invalid()
                layer.copy(edge = edge)
            } else layer.copy(band = number(2, 0.0, .5).toFloat())
            return setup.copy(layers = setup.layers.map { if (it == layer) next else it })
        }
        val old = setup.fabrics[id] ?: native.getOrNull(index)?.let(::FabricProperties) ?: FabricProperties()
        fun unit() = number(2, 0.0, 1.0).toFloat()
        val next = when (field) {
            "mass" -> old.copy(mass = number(2, .001, 10000.0).toFloat())
            "friction" -> old.copy(friction = number(2, 0.0, 4.0).toFloat())
            "iterations" -> old.copy(iterations = integer(2, 1..16))
            "damping" -> old.copy(damping = unit())
            "drag" -> old.copy(drag = unit())
            "lift" -> old.copy(lift = unit())
            "stretch" -> old.copy(stretch = unit())
            "bend" -> old.copy(bend = unit())
            "margin" -> old.copy(margin = unit())
            "self" -> old.copy(selfCollision = toggle(2))
            else -> invalid()
        }
        return setup.copy(fabrics = setup.fabrics + (id to next))
    }
}

internal fun CommandArguments.material(look: Appearance, variants: () -> List<String>): Appearance {
    count(when (op) {
        "reset" -> 1
        "channel" -> 3
        else -> 2
    })
    return when (op) {
        "reset" -> Appearance(model = look.model)
        "channel" -> {
            val channel = choice<Channel>(1)
            if (toggle(2) == look[channel]) look else look.toggle(channel)
        }
        "variant" -> {
            val name = text(1).takeUnless { it.equals("off", true) }
            if (name != null && name !in variants()) invalid()
            look.copy(variant = name)
        }
        "pbr" -> look.copy(pbr = toggle(1))
        "unlit" -> look.copy(unlit = toggle(1))
        "normals" -> look.copy(normals = toggle(1))
        "emission" -> look.copy(emission = toggle(1))
        "transmission" -> look.copy(transmission = toggle(1))
        "diffuse" -> look.copy(diffuseTransmission = toggle(1))
        else -> invalid()
    }
}
