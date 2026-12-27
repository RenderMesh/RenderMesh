package io.github.micheanl.rendermesh.preview.physics

import io.github.micheanl.rendermesh.Model
import io.github.micheanl.rendermesh.dynamics.ClothPatch
import io.github.micheanl.rendermesh.dynamics.ModelDynamics
import io.github.micheanl.rendermesh.dynamics.RigidBody
import io.github.micheanl.rendermesh.geometry.Topology
import io.github.micheanl.rendermesh.preview.ui.tr
import java.util.BitSet
import kotlinx.serialization.Serializable
import org.joml.Vector3f

internal enum class PinEdge(val axis: Int, val high: Boolean) {
    TOP(1, true), BOTTOM(1, false), LEFT(0, false), RIGHT(0, true), FRONT(2, true), BACK(2, false), FREE(-1, false);
    val title get() = tr("pin." + name.lowercase())

    companion object {
        fun available(model: Model, part: Int): List<PinEdge> {
            val section = model.parts.getOrNull(part) ?: return listOf(FREE)
            if (model.isClosed || section.indexCount < 3) return listOf(FREE)
            val mesh = model.mesh
            val first = mesh.position(mesh.indexAt(section.firstIndex), Vector3f())
            val next = Vector3f()
            var axes = 0
            for (i in section.firstIndex + 1 until section.firstIndex + section.indexCount) {
                mesh.position(mesh.indexAt(i), next)
                if (next.x != first.x) axes = axes or 1
                if (next.y != first.y) axes = axes or 2
                if (next.z != first.z) axes = axes or 4
                if (axes == 7) return entries
            }
            return entries.filter { it == FREE || axes and (1 shl it.axis) != 0 }
        }
    }
}

@Serializable
internal data class BodyProperties(
    val mass: Float, val damping: Float, val angular: Float, val bounce: Float, val friction: Float,
) {
    constructor(body: RigidBody) : this(body.mass, body.damping, body.angularDamping, body.rebound, body.friction)
    fun apply(body: RigidBody) = RigidBody(body.name, body.bone, body.group, body.excluded, body.shape, body.size,
        body.position, body.rotation, mass, damping, angular, bounce, friction, body.mode)

    fun validate() {
        require(mass.isFinite() && mass >= 0f && damping in 0f..1f && angular in 0f..1f)
        require(bounce.isFinite() && bounce >= 0f && friction.isFinite() && friction >= 0f)
    }
}

@Serializable
internal data class FabricProperties(
    val mass: Float = .4f, val margin: Float = .01f,
    val damping: Float = .025f, val drag: Float = .08f, val lift: Float = .03f,
    val friction: Float = .3f, val iterations: Int = 6, val stretch: Float = .96f, val bend: Float = .42f,
    val selfCollision: Boolean = false,
) {
    constructor(patch: ClothPatch) : this(patch.mass, patch.margin, patch.damping, patch.drag, patch.lift,
        patch.friction, patch.iterations.coerceIn(1, 16), patch.stretch, patch.bend, patch.excluded and (1 shl patch.group) == 0)

    fun validate() {
        require(mass.isFinite() && mass >= 0f && margin.isFinite() && margin >= 0f && iterations in 1..16)
        require(damping.isFinite() && drag.isFinite() && lift.isFinite() && friction.isFinite())
        require(stretch.isFinite() && bend.isFinite())
    }

    fun patch(name: String, part: Int, pins: IntArray, original: ClothPatch? = null): ClothPatch {
        val group = original?.group ?: 0
        val bit = 1 shl group
        val mask = original?.excluded ?: 0
        return ClothPatch(name, part, original?.rope ?: false, group,
            if (selfCollision) mask and bit.inv() else mask or bit, mass, margin, damping, drag, lift,
            friction, iterations, stretch, bend, original?.anchors.orEmpty(), pins)
    }
}

@Serializable
internal data class FabricLayer(val part: Int, val edge: PinEdge = PinEdge.TOP, val band: Float = .015f) {
    fun pins(model: Model): IntArray {
        val section = model.parts[part]
        require(section.topology == Topology.TRIANGLES && section.indexCount >= 3)
        if (edge == PinEdge.FREE) return IntArray(0)
        val mesh = model.mesh
        val position = Vector3f()
        val points = BitSet(mesh.vertexCount)
        var low = Float.POSITIVE_INFINITY
        var high = Float.NEGATIVE_INFINITY
        for (i in section.firstIndex until section.firstIndex + section.indexCount) {
            val id = mesh.indexAt(i)
            if (points[id]) continue
            points.set(id)
            val height = mesh.position(id, position).get(edge.axis)
            low = minOf(low, height)
            high = maxOf(high, height)
        }
        require(high > low) { tr("physics.flat") }
        val delta = (high - low) * band
        var index = points.nextSetBit(0)
        while (index >= 0) {
            val value = mesh.position(index, position).get(edge.axis)
            if (if (edge.high) value < high - delta else value > low + delta) points.clear(index)
            index = points.nextSetBit(index + 1)
        }
        return points.stream().toArray()
    }
}

@Serializable
internal data class SimulationSetup(
    val rigid: Boolean = true, val cloth: Boolean = true,
    val bodies: Map<Int, BodyProperties> = emptyMap(),
    val joints: Map<Int, JointProperties> = emptyMap(),
    val fabrics: Map<Int, FabricProperties> = emptyMap(),
    val layers: List<FabricLayer> = emptyList(),
) {
    fun available(model: Model) = rigid && model.dynamics.bodies.isNotEmpty() ||
        cloth && (model.dynamics.cloth.isNotEmpty() || layers.isNotEmpty())

    fun dynamics(model: Model): ModelDynamics {
        val source = model.dynamics
        if (bodies.isEmpty() && joints.isEmpty()) return source
        val links = if (joints.isEmpty()) source.joints else source.joints.mapIndexedNotNull { i, joint ->
            val values = joints[i]
            if (values == null) joint else if (values.enabled) values.apply(joint) else null
        }
        return ModelDynamics(source.bodies.mapIndexed { i, body -> bodies[i]?.apply(body) ?: body }, links, source.cloth)
    }

    fun patches(model: Model): List<ClothPatch> {
        if (!cloth) return emptyList()
        val native = model.dynamics.cloth
        if (layers.isEmpty() && fabrics.isEmpty()) return native
        return buildList {
            for ((index, patch) in native.withIndex()) {
                val params = fabrics[index]
                add(params?.patch(patch.name, patch.material, patch.pins, patch) ?: patch)
            }
            for (layer in layers) {
                val part = model.parts.getOrNull(layer.part) ?: continue
                if (native.any { it.material == layer.part }) continue
                val preset = fabrics[-layer.part - 1] ?: FabricProperties()
                add(preset.patch(part.material.name, layer.part, layer.pins(model)))
            }
        }
    }
}

@Serializable
internal data class SimulationSettings(
    val setup: SimulationSetup = SimulationSetup(), val paused: Boolean = false,
    val gravity: Double = -9.81, val windX: Double = 0.0, val windY: Double = 0.0, val windZ: Double = 0.0,
    val speed: Double = 1.0, val blocks: Boolean = true, val range: Double = 6.0,
) {
    fun validate() {
        require(gravity in -100.0..100.0 && speed in .05..4.0 && range in 1.0..16.0)
        require(windX in -100.0..100.0 && windY in -100.0..100.0 && windZ in -100.0..100.0)
        require(setup.layers.map { it.part }.distinct().size == setup.layers.size)
        require(setup.layers.all { it.part >= 0 && it.band in 0f..0.5f })
        setup.bodies.values.forEach { it.validate() }
        setup.fabrics.values.forEach { it.validate() }
    }
}

internal class SimulationClock {
    private var previous = 0L
    private var accumulated = 0.0
    fun reset() {
        previous = 0L
        accumulated = 0.0
    }

    fun advance(now: Long, rate: Double, paused: Boolean, single: Boolean): Double {
        val elapsed = if (previous == 0L) 0.0 else (now - previous).coerceAtLeast(0L) * 1e-9
        previous = now
        if (paused || single) {
            accumulated = 0.0
            return if (single) STEP else 0.0
        }
        accumulated = (accumulated + elapsed * rate).coerceAtMost(4.0 * STEP)
        val steps = (accumulated / STEP).toInt()
        val seconds = steps * STEP
        accumulated -= seconds
        return seconds
    }

    private companion object {
        const val STEP = 1.0 / 60.0
    }
}
