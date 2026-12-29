package io.github.micheanl.rendermesh

import io.github.micheanl.rendermesh.bootstrap.ClientEntrypoint
import io.github.micheanl.rendermesh.collision.Aabb
import io.github.micheanl.rendermesh.minecraft.ModelCollider
import io.github.micheanl.rendermesh.minecraft.WorldCollisions
import io.github.micheanl.rendermesh.render.resource.GpuResources
import io.github.micheanl.rendermesh.scene.RenderScene
import io.github.micheanl.rendermesh.scene.configureOrClose
import org.joml.Matrix4x3d
import org.joml.Vector3dc

private fun requirePosition(x: Double, y: Double, z: Double) {
    require(x.isFinite() && y.isFinite() && z.isFinite()) { "Position must be finite" }
}

@JvmSynthetic
internal fun placeModel(
    x: Double, y: Double, z: Double, scene: RenderScene?, load: () -> Model,
): PlacedModel {
    requirePosition(x, y, z)
    val result: PlacedModel
    load().configureOrClose {
        val model = this
        (scene ?: ClientEntrypoint.scene).upload(model).configureOrClose {
            val instance = instance(x, y, z)
            result = PlacedModel.bind(model, state, instance.transform, mesh.resources, this)
        }
    }
    return result
}

class PlacedModel private constructor(
    val model: Model,
    val state: ModelState,
    val transform: Matrix4x3d,
    private val resources: GpuResources,
    private var owner: AutoCloseable?,
) : AutoCloseable {
    private val thread = Thread.currentThread()
    private var collider: ModelCollider? = null
    private var clipIndex = -1
    private var playing = false
    private var looping = false
    private var time = 0.0
    private val localBounds by lazy(LazyThreadSafetyMode.NONE) { WorldCollisions.bounds(model) }
    val bounds get() = model.mesh.bounds
    val isPlaying get() = playing && !isClosed
    val isClosed get() = model.isClosed

    init {
        resources.track(AutoCloseable {
            owner = null
            model.close()
        })
    }

    @JvmSynthetic
    internal fun <T : AutoCloseable> own(resource: T): T = resource.configureOrClose {
        checkOpen()
        resources.track(this)
    }

    @JvmSynthetic
    internal fun bindCollision(handle: ModelCollider): ModelCollider = handle.configureOrClose {
        check(collider?.isClosed != false) { "This placement already has a collider" }
        collider = own(this)
    }

    fun syncBounds() {
        checkOpen()
        val handle = collider ?: return
        if (handle.isClosed) collider = null else handle.update(worldBounds())
    }

    fun worldBounds(): Aabb {
        checkOpen()
        return WorldCollisions.bounds(localBounds, transform)
    }

    fun moveTo(x: Double, y: Double, z: Double): PlacedModel {
        checkOpen()
        requirePosition(x, y, z)
        if (collider != null) {
            val updated = Matrix4x3d(transform).setTranslation(x, y, z)
            collider?.takeUnless { it.isClosed }?.update(WorldCollisions.bounds(localBounds, updated))
        }
        transform.setTranslation(x, y, z)
        return this
    }

    fun moveBy(delta: Vector3dc): PlacedModel =
        moveTo(transform.m30() + delta.x(), transform.m31() + delta.y(), transform.m32() + delta.z())

    fun play(name: String): PlacedModel = sample(name, 0f, null, true)

    fun play(name: String, loop: Boolean): PlacedModel = sample(name, 0f, loop, true)

    fun animate(name: String, seconds: Float): PlacedModel = sample(name, seconds, null, false)

    fun animate(name: String, seconds: Float, loop: Boolean): PlacedModel = sample(name, seconds, loop, false)

    private fun sample(name: String, seconds: Float, loop: Boolean?, start: Boolean): PlacedModel {
        checkOpen()
        require(seconds.isFinite()) { "Animation time must be finite" }
        val index = model.clipNames.requireIndex(name)
        val clip = state.animations[index]
        val repeat = loop ?: clip.loop
        if (clipIndex != index) state.reset()
        state.animate(index, seconds, repeat)
        clipIndex = index
        playing = start && clip.duration > 0f
        looping = repeat
        time = 0.0
        return this
    }

    fun advance(seconds: Float): PlacedModel {
        checkOpen()
        require(seconds.isFinite() && seconds >= 0f) { "Elapsed seconds must be finite and nonnegative" }
        if (!playing || seconds == 0f) return this
        val duration = state.animations[clipIndex].duration.toDouble()
        val next = time + seconds
        val sample = if (looping) next % duration else minOf(next, duration)
        state.animate(clipIndex, sample.toFloat(), false)
        time = sample
        if (!looping && time >= duration) playing = false
        return this
    }

    fun stop(): PlacedModel {
        checkOpen()
        playing = false
        clipIndex = -1
        state.reset()
        return this
    }

    private fun checkOpen() {
        check(!isClosed) { "Placed model is closed" }
        check(Thread.currentThread() === thread) { "Update a placed model on its render thread" }
    }

    override fun close() {
        owner?.close()
    }

    internal companion object {
        @JvmSynthetic
        fun bind(model: Model, state: ModelState, transform: Matrix4x3d, resources: GpuResources, owner: AutoCloseable) =
            PlacedModel(model, state, transform, resources, owner)
    }
}
