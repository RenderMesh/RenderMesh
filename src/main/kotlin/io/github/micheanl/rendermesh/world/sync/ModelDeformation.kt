package io.github.micheanl.rendermesh.world.sync

import io.github.micheanl.rendermesh.Model
import io.github.micheanl.rendermesh.ModelState
import io.github.micheanl.rendermesh.collision.Aabb
import io.github.micheanl.rendermesh.geometry.DynamicSurface
import io.github.micheanl.rendermesh.simulation.ModelSimulation
import io.github.micheanl.rendermesh.simulation.cloth.ClothTopology
import io.github.micheanl.rendermesh.world.WorldCollisions
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.IntBuffer
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import org.joml.Matrix4x3f
import org.joml.Vector3d

internal class ServerDynamics(
    model: Model, placement: Placement, private val bounds: Aabb, private val wind: Vector3d, private val gravity: Vector3d,
) : AutoCloseable {
    init {
        require(model.dynamics.bodies.isNotEmpty() || model.dynamics.cloth.isNotEmpty()) { "Model has no dynamics" }
        require((model.skeleton?.size ?: 0) <= MAX_JOINTS) { "Too many simulated joints" }
        val scale = placement.scale
        require(scale.x == scale.y && scale.y == scale.z) { "Simulated models need uniform scale" }
        require(wind.isFinite && gravity.isFinite)
    }

    private val simulation = ModelSimulation(model, placement.scale.x).also {
        if ((it.state.surface?.size ?: 0) > MAX_PARTICLES) {
            it.close()
            throw IllegalArgumentException("Too many cloth particles")
        }
    }
    val animation = Playback(model, simulation.state)
    private val matrix = Matrix4f()
    private val affine = Matrix4x3f()
    private var sweep: Aabb? = null

    fun save(): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use {
            for (value in listOf(wind, gravity)) {
                it.writeDouble(value.x)
                it.writeDouble(value.y)
                it.writeDouble(value.z)
            }
            simulation.rigidBodies?.world?.checkpoint(null, it)
            simulation.cloth?.checkpoint(null, it)
        }
        return bytes.toByteArray()
    }

    fun restore(input: DataInputStream) {
        simulation.rigidBodies?.world?.checkpoint(input, null)
        simulation.cloth?.checkpoint(input, null)
        require(input.read() == -1) { "Incompatible simulation data" }
    }

    fun impulse(index: Int, point: Vec3, momentum: Vec3) {
        val bodies = checkNotNull(simulation.rigidBodies) { "Model has no rigid bodies" }
        bodies.impulse(index, Vector3d(point.x, point.y, point.z), Vector3d(momentum.x, momentum.y, momentum.z))
        lookAhead()
    }

    private fun lookAhead() {
        val step = 1.0 / TICKS_PER_SECOND
        val bodies = simulation.rigidBodies?.world?.sweep(step, gravity)
        val cloth = simulation.cloth?.sweep(step, gravity, wind)
        sweep = if (bodies != null && cloth != null) bodies.union(cloth) else bodies ?: cloth
    }

    fun area(placement: Placement): Aabb {
        val rest = WorldCollisions.bounds(bounds, placement.matrix()).inflate(1.0)
        return sweep?.union(rest) ?: rest
    }

    fun detach() {
        sweep = null
    }

    fun update(
        placement: Placement, clip: Clip?, tick: Double, world: WorldCollisions, seconds: Double, reset: Boolean,
    ): Deformation {
        val root = placement.matrix()
        if (reset) {
            simulation.rigidBodies?.reset()
            simulation.cloth?.reset()
        }
        animation.sample(clip, tick, reset = true)
        if (seconds == 0.0) simulation.update(root, 0.0, wind = wind, gravity = gravity)
        else world.update(simulation, root, seconds, area(placement), wind, gravity)
        lookAhead()
        val pose = simulation.state.pose
        val joints = FloatArray((pose?.skeleton?.size ?: 0) * JOINT_VALUES)
        if (pose != null) {
            for (i in 0 until pose.skeleton.size) pose.localDelta(i, matrix).get4x3(affine).get(joints, i * JOINT_VALUES)
        }
        val surface = simulation.state.surface
        val particles = IntArray((surface?.size ?: 0) * PARTICLE_VALUES)
        surface?.writeVertices(IntBuffer.wrap(particles))
        return Deformation(joints, particles)
    }

    override fun close() = simulation.close()
}

internal fun Deformation.createSurface(model: Model): DynamicSurface? {
    require(joints.size == (model.skeleton?.size ?: 0) * JOINT_VALUES) { "Incompatible synchronized skeleton" }
    if (particles.isEmpty()) return null
    val panels = model.dynamics.cloth.map { ClothTopology(model, it) }
    val size = particles.size / PARTICLE_VALUES
    require(panels.sumOf { it.particles.size } == size) { "Incompatible synchronized cloth" }
    val surface = DynamicSurface(model.mesh.vertexCount, size)
    try {
        var offset = 0
        for (panel in panels) {
            panel.bind(surface, offset)
            offset += panel.particles.size
        }
        return surface
    } catch (failure: Throwable) {
        surface.close()
        throw failure
    }
}

internal fun Deformation.applyTo(state: ModelState) {
    val pose = state.pose
    require(joints.size == (pose?.skeleton?.size ?: 0) * JOINT_VALUES)
    val surface = state.surface
    require(particles.size == (surface?.size ?: 0) * PARTICLE_VALUES)
    if (pose != null) {
        val affine = Matrix4x3f()
        val delta = Matrix4f()
        for (i in 0 until pose.skeleton.size) pose.set(i, delta.set(affine.set(joints, i * JOINT_VALUES)))
    }
    if (surface != null) {
        val position = Vector3d()
        val normal = Vector3d()
        for (i in 0 until surface.size) {
            val index = i * PARTICLE_VALUES
            val bits = particles[index + 3]
            position.set(Float.fromBits(particles[index]).toDouble(), Float.fromBits(particles[index + 1]).toDouble(),
                Float.fromBits(particles[index + 2]).toDouble())
            normal.set(bits.toByte() / 127.0, (bits shr 8).toByte() / 127.0, (bits shr 16).toByte() / 127.0)
            surface.set(i, position, normal)
        }
        surface.publish()
    }
}
