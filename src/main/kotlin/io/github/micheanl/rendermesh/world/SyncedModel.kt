package io.github.micheanl.rendermesh.world

import io.github.micheanl.rendermesh.Model
import io.github.micheanl.rendermesh.collision.Aabb
import io.github.micheanl.rendermesh.collision.rig.CollisionRig
import io.github.micheanl.rendermesh.collision.rig.ModelHitboxes
import io.github.micheanl.rendermesh.world.sync.Clip
import io.github.micheanl.rendermesh.world.sync.LevelModels
import io.github.micheanl.rendermesh.world.sync.ModelRecord
import io.github.micheanl.rendermesh.world.sync.ModelShape
import io.github.micheanl.rendermesh.world.sync.ModelSolids
import io.github.micheanl.rendermesh.world.sync.Motion
import io.github.micheanl.rendermesh.world.sync.Placement
import io.github.micheanl.rendermesh.world.sync.Playback
import io.github.micheanl.rendermesh.world.sync.ServerDynamics
import io.github.micheanl.rendermesh.world.sync.Solidity
import io.github.micheanl.rendermesh.world.sync.TICKS_PER_SECOND
import net.minecraft.world.phys.Vec3
import org.joml.Vector3d

class SyncedModel internal constructor(private val owner: LevelModels, initial: ModelRecord) : AutoCloseable {
    val id = initial.id
    var isClosed = false
        private set
    internal var lastChange = -1L
    internal var record = initial
        private set(value) {
            if (field == value) return
            field = value
            owner.changed(this)
        }
    private var loaded: Model? = null
    private val model get() = loaded ?: owner.assets.acquire(record.asset).also { loaded = it }
    private val measured by lazy(LazyThreadSafetyMode.NONE) {
        require(model.mesh.vertexCount > 0) { "Model has no vertices" }
        ModelHitboxes.measure(model)
    }
    private var animation: Playback? = null
    private var dynamics: ServerDynamics? = null
    private var duration = 0.0
    private var shape: ModelShape? = null
    private val solids = ModelSolids(owner.level, ::impact)
    private var listener: ImpactListener? = null
    private var body: PhysicsBody? = null
    private var projectileMass = 1.0
    private val environment by lazy(LazyThreadSafetyMode.NONE) { WorldCollisions(owner.level, includeEntities = true) }
    private val now get() = owner.clock.toDouble()

    private fun checkOpen() {
        owner.checkThread()
        check(!isClosed) { "Model is closed" }
    }

    private inline fun edit(block: () -> Unit): SyncedModel {
        checkOpen()
        block()
        return this
    }

    fun snapshot(): WorldModelSnapshot {
        checkOpen()
        return record.snapshot(owner.clock)
    }

    fun moveTo(x: Double, y: Double, z: Double) = edit {
        place(record.placement.copy(position = Vec3(x, y, z)))
    }

    fun teleport(x: Double, y: Double, z: Double) = edit {
        place(record.placement.copy(position = Vec3(x, y, z)), true)
    }

    @JvmOverloads
    fun rotate(yaw: Float, pitch: Float = 0f, roll: Float = 0f) = edit {
        place(record.placement.copy(yaw = yaw, pitch = pitch, roll = roll))
    }

    fun scale(size: Double) = scale(size, size, size)

    fun scale(x: Double, y: Double, z: Double) = edit {
        val next = Vec3(x, y, z)
        require(dynamics == null || next == record.placement.scale) { "Stop simulation before changing scale" }
        place(record.placement.copy(scale = next))
    }

    fun visible(value: Boolean) = edit { record = record.copy(appearance = record.appearance.copy(visible = value)) }
    fun tint(rgb: Int) = edit { record = record.copy(appearance = record.appearance.copy(tint = rgb)) }
    fun castsShadow(value: Boolean) = edit { record = record.copy(appearance = record.appearance.copy(shadow = value)) }

    @JvmOverloads
    fun play(name: String, loop: Boolean = true, speed: Float = 1f) = edit {
        val clip = Clip(name, owner.clock, speed = speed, loop = loop)
        duration = model.animations[model.clipNames.requireIndex(name)].duration.toDouble()
        playback(clip)
    }

    fun pause() = edit {
        val clip = record.playback ?: return@edit
        if (!clip.paused) playback(clip.copy(start = owner.clock, offset = clip.time(now), paused = true))
    }

    fun resume() = edit {
        val clip = record.playback ?: return@edit
        if (clip.paused) playback(clip.copy(start = owner.clock, paused = false))
    }

    fun seek(seconds: Double) = edit {
        val clip = checkNotNull(record.playback) { "Play an animation first" }
        if (seconds != clip.time(now)) playback(clip.copy(start = owner.clock, offset = seconds))
    }

    fun speed(rate: Float) = edit {
        val clip = checkNotNull(record.playback) { "Play an animation first" }
        if (rate != clip.speed) playback(clip.copy(start = owner.clock, offset = clip.time(now), speed = rate))
    }

    fun stop() = edit {
        if (record.playback != null) playback(null)
    }

    private fun Clip.atCurrentTick(): Clip =
        if (duration == 0.0 || !loop && time(now) >= duration) copy(start = owner.clock, offset = duration, paused = true) else this

    private fun playback(clip: Clip?) {
        val next = clip?.atCurrentTick()
        val current = dynamics
        if (current != null) {
            simulateStep(current, clip = next)
        } else if (shape is ModelShape.Animated) {
            animation?.sample(next, now)
            place(record.placement)
        }
        record = record.copy(playback = next)
    }

    @JvmOverloads
    fun solid(restitution: Double = record.collision.restitution) = edit {
        val box = measured.bounds
        solid(if (minOf(box.width, box.height, box.depth) < 1e-4) box.inflate(1e-4) else box, restitution)
    }

    @JvmOverloads
    fun solid(local: Aabb, restitution: Double = record.collision.restitution) = solid(listOf(local), restitution)

    @JvmOverloads
    fun solid(parts: List<Aabb>, restitution: Double = record.collision.restitution) = edit {
        configure(ModelShape.Fixed(parts), restitution)
    }

    @JvmOverloads
    fun animatedHitboxes(restitution: Double = record.collision.restitution) = edit {
        if (dynamics == null) animation = Playback(model).also { it.sample(record.playback, now) }
        configure(ModelShape.Animated(CollisionRig(measured.boxes)), restitution)
    }

    fun nonSolid() = edit {
        stopPhysics()
        solids.close()
        shape = null
        record = record.copy(collision = Solidity.EMPTY)
    }

    fun onImpact(action: ImpactListener?) = edit { listener = action }

    private fun impact(hit: ModelImpact) {
        body?.let {
            if (it.impact(hit, projectileMass)) record = record.copy(motion = it.motion())
        }
        listener?.onImpact(hit)
    }

    private fun configure(next: ModelShape, restitution: Double) {
        val collision = next.transform(record.placement, animation?.state, restitution)
        commit(record.placement, collision)
        shape = next
    }

    private fun place(placement: Placement, teleport: Boolean = false) {
        val collision = shape?.transform(placement, animation?.state, record.collision.restitution) ?: Solidity.EMPTY
        commit(placement, collision)
        if (teleport) {
            record = record.copy(discontinuity = record.discontinuity + 1)
            dynamics?.let { simulateStep(it, reset = true) }
        }
    }

    private fun commit(placement: Placement, collision: Solidity) {
        solids.apply(collision, placement.position)
        body?.let {
            if (collision.boxes != record.collision.boxes) it.reshape(collision.boxes)
            if (record.placement.position != placement.position) it.moveTo(placement.position)
            it.rebound = collision.restitution
        }
        record = record.copy(placement = placement, collision = collision, motion = body?.motion())
    }

    @JvmOverloads
    fun physics(
        mass: Double = 1.0, gravity: Double = 9.81, rebound: Double = record.collision.restitution,
        friction: Double = 0.5, drag: Double = 0.0, projectileMass: Double = 1.0,
    ) = edit {
        require(mass.isFinite() && mass > 0 && gravity.isFinite() && rebound in 0.0..1.0)
        require(friction.isFinite() && friction >= 0 && drag.isFinite() && drag >= 0)
        require(projectileMass.isFinite() && projectileMass > 0)
        if (shape == null) solid(rebound)
        val collision = record.collision.copy(restitution = rebound)
        val p = record.placement.position
        val next = PhysicsBody(environment, collision.boxes.first(), mass)
        if (collision.boxes.size > 1) next.reshape(collision.boxes)
        next.moveTo(p)
        body?.let { next.velocity.set(it.velocity) }
        next.gravity = gravity
        next.rebound = rebound
        next.friction = friction
        next.drag = drag
        this.projectileMass = projectileMass
        solids.apply(collision, p)
        body = next
        record = record.copy(motion = next.motion(), collision = collision)
    }

    fun stopPhysics() = edit {
        body = null
        record = record.copy(motion = null)
    }

    fun impulse(x: Double, y: Double, z: Double) = edit {
        val current = checkNotNull(body) { "Enable physics first" }
        current.impulse(Vector3d(x, y, z))
        record = record.copy(motion = current.motion())
    }

    private fun PhysicsBody.motion() = Motion(Vec3(velocity.x, velocity.y, velocity.z), grounded)

    @JvmOverloads
    fun simulate(wind: Vec3 = Vec3.ZERO, gravity: Vec3 = Vec3(0.0, -9.81, 0.0)) = edit {
        val next = ServerDynamics(model, record.placement, measured.bounds,
            Vector3d(wind.x, wind.y, wind.z), Vector3d(gravity.x, gravity.y, gravity.z))
        try {
            simulateStep(next, reset = true)
        } catch (failure: Throwable) {
            next.close()
            throw failure
        }
        dynamics?.close()
        dynamics = next
        animation = next.animation
    }

    fun rigidImpulse(index: Int, point: Vec3, momentum: Vec3) = edit {
        checkNotNull(dynamics) { "Enable simulation first" }.impulse(index, point, momentum)
    }

    fun stopSimulation() = edit {
        val current = dynamics ?: return@edit
        dynamics = null
        animation = null
        current.close()
        record = record.copy(deformation = null)
        if (shape is ModelShape.Animated) {
            animation = Playback(model).also { it.sample(record.playback, now) }
            place(record.placement)
        }
    }

    private fun simulateStep(
        current: ServerDynamics, seconds: Double = 0.0, clip: Clip? = record.playback, reset: Boolean = false,
    ) {
        environment.ignored = solids.handle
        val deformation = current.update(record.placement, clip, now, environment, seconds, reset)
        val hitboxes = shape
        if (hitboxes is ModelShape.Animated) {
            val next = hitboxes.transform(record.placement, current.animation.state, record.collision.restitution)
            commit(record.placement, next)
        }
        record = record.copy(deformation = deformation)
    }

    internal fun advance() {
        val clip = record.playback
        if (clip != null && !clip.paused) {
            val next = clip.atCurrentTick()
            if (next !== clip) record = record.copy(playback = next)
            if (dynamics == null && shape is ModelShape.Animated) {
                animation?.sample(next, now)
                place(record.placement)
            }
        }
        advanceBody()
        dynamics?.let { simulateStep(it, 1.0 / TICKS_PER_SECOND) }
    }

    private fun advanceBody() {
        val current = body ?: return
        environment.ignored = solids.handle
        current.step(1.0 / TICKS_PER_SECOND)
        val position = Vec3(current.position.x, current.position.y, current.position.z)
        solids.apply(record.collision, position)
        record = record.copy(placement = record.placement.copy(position = position), motion = current.motion())
    }

    override fun close() {
        if (isClosed) return
        owner.checkThread()
        isClosed = true
        owner.remove(this)
        solids.close()
        listener = null
        dynamics?.close()
        if (loaded != null) owner.assets.release(record.asset)
    }
}
