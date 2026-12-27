package io.github.micheanl.rendermesh.simulation

import io.github.micheanl.rendermesh.Model
import io.github.micheanl.rendermesh.collision.Aabb
import io.github.micheanl.rendermesh.simulation.cloth.ClothSimulation
import io.github.micheanl.rendermesh.simulation.rigid.SkeletonDynamics
import kotlin.time.Duration
import kotlin.time.DurationUnit
import org.joml.Matrix4x3dc
import org.joml.Vector3dc

class ModelSimulation @JvmOverloads constructor(model: Model, scale: Double = 1.0) : AutoCloseable {
    init {
        check(!model.isClosed) { "Model is closed" }
        require(scale.isFinite() && scale > 0.0)
    }

    val rigidBodies = if (model.dynamics.bodies.isEmpty()) null else {
        SkeletonDynamics(model.dynamics, model.skeleton, scale)
    }
    val cloth = try {
        if (model.dynamics.cloth.isEmpty()) null else ClothSimulation(model, scale)
    } catch (failure: Throwable) {
        rigidBodies?.close()
        throw failure
    }
    val state = model.newState(cloth?.surface)
    var isClosed = false
        private set

    override fun close() {
        if (isClosed) return
        isClosed = true
        try {
            cloth?.close()
        } finally {
            rigidBodies?.close()
        }
    }

    fun reset(root: Matrix4x3dc) {
        check(!isClosed) { "Simulation is closed" }
        requireRoot(root)
        state.reset()
        rigidBodies?.reset()
        cloth?.reset()
        update(root, 0.0)
    }

    fun update(
        root: Matrix4x3dc,
        elapsed: Duration,
        blocks: List<Aabb> = emptyList(),
        wind: Vector3dc = CALM,
        gravity: Vector3dc = GRAVITY,
    ) = update(root, elapsed.toDouble(DurationUnit.SECONDS), blocks, wind, gravity)

    @JvmOverloads
    fun update(
        root: Matrix4x3dc,
        seconds: Double,
        blocks: List<Aabb> = emptyList(),
        wind: Vector3dc = CALM,
        gravity: Vector3dc = GRAVITY,
    ) {
        check(!isClosed) { "Simulation is closed" }
        requireStep(root, seconds, gravity, wind)
        rigidBodies?.update(state.pose, root, seconds, blocks, gravity)
        cloth?.update(root, seconds, state.pose, state.morphs, rigidBodies, blocks, wind, gravity)
    }
}
