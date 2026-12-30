package io.github.micheanl.rendermesh.simulation.cloth

import io.github.micheanl.rendermesh.Model
import io.github.micheanl.rendermesh.animation.MorphWeights
import io.github.micheanl.rendermesh.animation.Pose
import io.github.micheanl.rendermesh.collision.Aabb
import io.github.micheanl.rendermesh.dynamics.ClothPatch
import io.github.micheanl.rendermesh.ffm.ClothColliders
import io.github.micheanl.rendermesh.geometry.DynamicSurface
import io.github.micheanl.rendermesh.simulation.CALM
import io.github.micheanl.rendermesh.simulation.GRAVITY
import io.github.micheanl.rendermesh.simulation.requireStep
import io.github.micheanl.rendermesh.simulation.rigid.SkeletonDynamics
import java.io.DataInputStream
import java.io.DataOutputStream
import kotlin.math.ceil
import org.joml.Matrix4x3d
import org.joml.Matrix4x3dc
import org.joml.Vector3d
import org.joml.Vector3dc
import org.joml.Vector3f

class ClothSimulation(model: Model, scale: Double, patches: List<ClothPatch> = model.dynamics.cloth) : AutoCloseable {
    val surface: DynamicSurface
    private val inverse = Matrix4x3d()
    private val identity = Matrix4x3d()
    private val colliders = ClothColliders()
    private val panels: Array<ClothPanel>
    private var fresh = true
    private var initialized = false
    private val local = Vector3f()
    private val world = Matrix4x3d()
    val isGpuAccelerated get() = surface.resident != null

    internal interface Solver : DynamicSurface.Resident {
        fun dispatch(colliders: ClothColliders, reset: Boolean, steps: Int)
    }

    init {
        check(!model.isClosed) { "Model is closed" }
        require(patches.isNotEmpty() && scale.isFinite() && scale > 0.0)
        val meshes = patches.map { ClothTopology(model, it) }
        val count = meshes.fold(0) { total, mesh -> Math.addExact(total, mesh.particles.size) }
        surface = DynamicSurface(model.mesh.vertexCount, count)
        var base = 0
        panels = try {
            Array(meshes.size) {
                val mesh = meshes[it]
                require(mesh.particles.isNotEmpty())
                mesh.bind(surface, base)
                val region = surface.Region(base, mesh.particles.size)
                ClothPanel(mesh, scale, region).also { base += mesh.particles.size }
            }
        } catch (failure: Throwable) {
            surface.close()
            throw failure
        }
    }

    override fun close() {
        colliders.close()
        surface.close()
    }

    internal fun sweep(seconds: Double, gravity: Vector3dc, wind: Vector3dc): Aabb {
        checkOpen()
        check(!fresh && !isGpuAccelerated)
        var area = panels.first().state.sweep(seconds, gravity, wind)
        for (i in 1 until panels.size) area = area.union(panels[i].state.sweep(seconds, gravity, wind))
        return area
    }

    internal fun checkpoint(input: DataInputStream?, output: DataOutputStream?) {
        checkOpen()
        check(!fresh && !isGpuAccelerated)
        for (panel in panels) panel.state.checkpoint(input, output)
    }

    fun reset() {
        checkOpen()
        fresh = true
    }

    private fun checkOpen() = check(!surface.isClosed) { "Cloth simulation is closed" }

    fun position(vertex: Int, out: Vector3d): Vector3d {
        checkOpen()
        var index = surface.indexOf(vertex)
        require(index >= 0)
        if (isGpuAccelerated) {
            surface.position(index, local)
            return world.transformPosition(out.set(local))
        }
        for (panel in panels) {
            if (index < panel.size) return panel.state.position(index, out)
            index -= panel.size
        }
        error("Unknown cloth vertex")
    }

    fun update(
        root: Matrix4x3dc,
        seconds: Double,
        pose: Pose? = null,
        expressions: MorphWeights? = null,
        skeleton: SkeletonDynamics? = null,
        blocks: List<Aabb> = emptyList(),
        wind: Vector3dc = CALM,
        gravity: Vector3dc = GRAVITY,
    ) {
        checkOpen()
        requireStep(root, seconds, gravity, wind)
        if (!initialized) {
            surface.resident = accelerator?.invoke(surface, panels)
            initialized = true
        }
        val device = surface.resident as? Solver
        root.invert(inverse)
        val steps = ceil(seconds * HERTZ).toInt()
        val dt = if (steps == 0) 0.0 else seconds / steps
        val rigid = skeleton?.world
        val linked = if (device != null) rigid?.resident(pose, root) else null
        colliders.collect(rigid, blocks, linked)
        for (panel in panels) {
            if (linked == null) panel.attach(pose, root, expressions, rigid, fresh)
            else panel.attach(null, identity, expressions, null, fresh)
            panel.state.update(dt, steps, fresh, inverse, colliders, gravity, wind, device != null)
        }
        if (device != null) {
            device.dispatch(colliders, fresh, steps)
            world.set(root)
            surface.advance()
        } else surface.publish()
        fresh = false
    }

    companion object {
        internal var accelerator: ((DynamicSurface, Array<ClothPanel>) -> Solver?)? = null
        private const val HERTZ = 60.0
    }
}
