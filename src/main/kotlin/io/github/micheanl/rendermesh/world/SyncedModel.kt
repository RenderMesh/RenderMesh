package io.github.micheanl.rendermesh.world

import io.github.micheanl.rendermesh.Model
import io.github.micheanl.rendermesh.collision.Aabb
import io.github.micheanl.rendermesh.collision.rig.CollisionRig
import io.github.micheanl.rendermesh.collision.rig.ModelHitboxes
import io.github.micheanl.rendermesh.world.interaction.ModelParts
import io.github.micheanl.rendermesh.world.interaction.Targets
import io.github.micheanl.rendermesh.world.storage.BodyState
import io.github.micheanl.rendermesh.world.storage.SavedModel
import io.github.micheanl.rendermesh.world.sync.Change
import io.github.micheanl.rendermesh.world.sync.Clip
import io.github.micheanl.rendermesh.world.sync.LevelModels
import io.github.micheanl.rendermesh.world.sync.MissingModelResource
import io.github.micheanl.rendermesh.world.sync.ModelRecord
import io.github.micheanl.rendermesh.world.sync.ModelResources
import io.github.micheanl.rendermesh.world.sync.ModelShape
import io.github.micheanl.rendermesh.world.sync.ModelSolids
import io.github.micheanl.rendermesh.world.sync.Motion
import io.github.micheanl.rendermesh.world.sync.Placement
import io.github.micheanl.rendermesh.world.sync.Playback
import io.github.micheanl.rendermesh.world.sync.ServerDynamics
import io.github.micheanl.rendermesh.world.sync.Solidity
import io.github.micheanl.rendermesh.world.sync.TICKS_PER_SECOND
import io.github.micheanl.rendermesh.world.sync.Terrain
import java.io.DataInputStream
import java.util.UUID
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
            forgetPatch()
            val previous = field
            field = value
            owner.changed(this, previous)
        }

    private var compared: ModelRecord? = null
    private var patch: Change? = null

    internal fun patchSince(previous: ModelRecord?): Change? {
        if (compared !== previous || patch == null) {
            compared = previous
            patch = Change.between(previous, record)
        }
        return patch
    }

    internal fun forgetPatch() {
        compared = null
        patch = null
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
    private var parts: ModelParts? = null
    private var body: PhysicsBody? = null
    private var projectileMass = 1.0
    private val environment by lazy(LazyThreadSafetyMode.NONE) { WorldCollisions(owner.level, includeEntities = true) }
    private var frozen: Long? = null
    private val clock get() = frozen ?: owner.clock
    private val now get() = clock.toDouble()

    val isSleeping get() = frozen != null
    internal var region: Terrain? = null

    internal fun footprint(): Terrain {
        val p = record.placement.position
        var local = record.collision.boxes.reduceOrNull(Aabb::union)
        for (zone in record.targets.zones) local = local?.union(zone.box) ?: zone.box
        var area = local?.moved(p.x, p.y, p.z) ?: Aabb(p.x, p.y, p.z, p.x, p.y, p.z)
        body?.let { area = area.union(it.sweep(1.0 / TICKS_PER_SECOND)) }
        dynamics?.let { area = area.union(it.area(record.placement)) }
        return Terrain(area)
    }

    internal fun setAwake(ready: Boolean) {
        if (isClosed || ready != isSleeping) return
        if (ready) {
            val elapsed = owner.clock - clock
            frozen = null
            val clip = record.playback
            if (clip != null) record = record.copy(playback = clip.copy(start = clip.start + elapsed))
            solids.apply(record.collision, record.placement.position)
        } else {
            frozen = owner.clock
            solids.close()
        }
        owner.changed(this)
    }

    private fun checkOpen() {
        owner.checkThread()
        check(!isClosed) { "Model is closed" }
    }

    private inline fun edit(block: () -> Unit): SyncedModel {
        checkOpen()
        block()
        return this
    }

    val persistentId get() = record.identity.persistentId
    private var behaviorId: String? = null

    fun behavior(key: String) = edit {
        if (behaviorId == key) return@edit
        check(behaviorId == null) { "The model already has a behavior" }
        behaviorId = key
        try {
            WorldModels.bind(key, this)
        } catch (failure: Throwable) {
            behaviorId = null
            throw failure
        }
    }

    @JvmOverloads
    fun persistent(key: String = persistentId ?: "rendermesh:${UUID.randomUUID()}") = edit {
        if (key == persistentId) return@edit
        owner.identify(this, key)
        record = record.copy(identity = record.identity.copy(persistentId = key))
    }

    fun temporary() = edit {
        owner.identify(this, null)
        record = record.copy(identity = record.identity.copy(persistentId = null))
    }

    internal fun verifyResource(catalog: ModelResources) {
        try {
            model
        } catch (_: MissingModelResource) {
            return
        }
        val digest = checkNotNull(catalog.fingerprint(record.asset))
        record = record.copy(identity = record.identity.copy(fingerprint = digest))
    }

    internal fun saved(): SavedModel {
        checkOpen()
        val clip = record.playback
        return SavedModel(
            checkNotNull(persistentId), record.asset.toString(), record.placement, record.appearance,
            clip?.copy(start = 0, offset = clip.time(now)), (shape as? ModelShape.Fixed)?.local.orEmpty(),
            shape is ModelShape.Animated, record.collision.restitution,
            body?.let { BodyState(it.mass, it.gravity, it.friction, it.drag, projectileMass, it.motion()) },
            dynamics?.save(), behaviorId, parts?.definitions.orEmpty(),
            record.identity.fingerprint.takeIf { dynamics != null },
        )
    }

    internal fun restore(state: SavedModel) {
        persistent(state.key)
        if (state.simulationHash != null) {
            owner.verify(this)
            require(record.identity.fingerprint == state.simulationHash) { "Saved simulation asset changed: ${state.resource}" }
        }
        record = record.copy(placement = state.placement, appearance = state.appearance)
        state.clip?.let {
            duration = model.animations[model.clipNames.requireIndex(it.name)].duration.toDouble()
            playback(it.copy(start = clock))
        }
        if (state.animated) animatedHitboxes(state.bounce)
        else if (state.local.isNotEmpty()) solid(state.local, state.bounce)
        state.simulation?.let { DataInputStream(it.inputStream()) }?.use { input ->
            fun vector() = Vec3(input.readDouble(), input.readDouble(), input.readDouble())
            simulate(vector(), vector())
            val current = checkNotNull(dynamics)
            current.restore(input)
            simulateStep(current)
        }
        state.body?.let {
            physics(it.mass, it.gravity, state.bounce, it.friction, it.drag, it.projectileMass)
            checkNotNull(body).restore(it.motion.velocity, it.motion.grounded)
            record = record.copy(motion = it.motion)
        }
        state.parts.forEach { (name, box) -> part(name, box) }
        state.behavior?.let(::behavior)
    }

    fun snapshot(): WorldModelSnapshot {
        checkOpen()
        return record.snapshot(clock)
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
        val clip = Clip(name, clock, speed = speed, loop = loop)
        duration = model.animations[model.clipNames.requireIndex(name)].duration.toDouble()
        playback(clip)
    }

    fun pause() = edit {
        val clip = record.playback ?: return@edit
        if (!clip.paused) playback(clip.copy(start = clock, offset = clip.time(now), paused = true))
    }

    fun resume() = edit {
        val clip = record.playback ?: return@edit
        if (clip.paused) playback(clip.copy(start = clock, paused = false))
    }

    fun seek(seconds: Double) = edit {
        val clip = checkNotNull(record.playback) { "Play an animation first" }
        if (seconds != clip.time(now)) playback(clip.copy(start = clock, offset = seconds))
    }

    fun speed(rate: Float) = edit {
        val clip = checkNotNull(record.playback) { "Play an animation first" }
        if (rate != clip.speed) playback(clip.copy(start = clock, offset = clip.time(now), speed = rate))
    }

    fun stop() = edit {
        if (record.playback != null) playback(null)
    }

    private fun Clip.atCurrentTick(): Clip =
        if (duration == 0.0 || !loop && time(now) >= duration) copy(start = clock, offset = duration, paused = true) else this

    private fun playback(clip: Clip?) {
        val next = clip?.atCurrentTick()
        val current = dynamics
        if (current != null) {
            simulateStep(current, clip = next)
        } else if (shape is ModelShape.Animated || parts?.animated == true) {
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
        record = record.copy(collision = Solidity.EMPTY, targets = targets(record.placement, Solidity.EMPTY))
    }

    fun part(name: String, local: Aabb) = edit {
        val registry = parts ?: ModelParts().also { parts = it }
        registry.define(name, local)
        record = record.copy(targets = targets(record.placement, record.collision))
    }

    @JvmOverloads
    fun onInteract(part: String = "", listener: InteractionListener) = bind(part, ModelAction.USE, listener)

    @JvmOverloads
    fun onAttack(part: String = "", listener: InteractionListener) = bind(part, ModelAction.ATTACK, listener)

    @JvmOverloads
    fun onPick(part: String = "", listener: InteractionListener) = bind(part, ModelAction.PICK, listener)

    internal fun handler(part: String?, action: ModelAction) = parts?.handler(part, action)

    private fun bind(name: String, action: ModelAction, listener: InteractionListener) = edit {
        val registry = parts ?: ModelParts().also { parts = it }
        registry.bind(name, action, listener, record.collision.boxes.isNotEmpty(), { model }, { measured })
        if (registry.animated && animation == null) animation = Playback(model).also { it.sample(record.playback, now) }
        record = record.copy(targets = targets(record.placement, record.collision))
    }

    private fun targets(placement: Placement, collision: Solidity): Targets =
        parts?.targets(placement, animation?.state, collision.boxes.isNotEmpty()) ?: Targets.EMPTY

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
        if (teleport) dynamics?.detach()
        commit(placement, collision)
        if (teleport) {
            record = record.copy(discontinuity = record.discontinuity + 1)
            dynamics?.let { simulateStep(it, reset = true) }
        }
    }

    private fun commit(placement: Placement, collision: Solidity) {
        if (!isSleeping) solids.apply(collision, placement.position)
        body?.let {
            if (collision.boxes != record.collision.boxes) it.reshape(collision.boxes)
            if (record.placement.position != placement.position) it.moveTo(placement.position)
            it.rebound = collision.restitution
        }
        record = record.copy(placement = placement, collision = collision, motion = body?.motion(),
            targets = targets(placement, collision))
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
        if (!isSleeping) solids.apply(collision, p)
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
        owner.changed(this)
    }

    fun rigidImpulse(index: Int, point: Vec3, momentum: Vec3) = edit {
        checkNotNull(dynamics) { "Enable simulation first" }.impulse(index, point, momentum)
        owner.changed(this)
    }

    fun stopSimulation() = edit {
        val current = dynamics ?: return@edit
        dynamics = null
        animation = null
        current.close()
        record = record.copy(deformation = null)
        if (shape is ModelShape.Animated || parts?.animated == true) {
            animation = Playback(model).also { it.sample(record.playback, now) }
            place(record.placement)
        }
    }

    private fun simulateStep(
        current: ServerDynamics, seconds: Double = 0.0, clip: Clip? = record.playback, reset: Boolean = false,
    ) {
        environment.ignored = solids.handle
        val before = record
        val deformation = current.update(record.placement, clip, now, environment, seconds, reset)
        val hitboxes = shape
        if (hitboxes is ModelShape.Animated) {
            val next = hitboxes.transform(record.placement, current.animation.state, record.collision.restitution)
            commit(record.placement, next)
        }
        record = record.copy(deformation = deformation, targets = parts?.targets(
            record.placement, current.animation.state, record.collision.boxes.isNotEmpty()) ?: Targets.EMPTY)
        if (before === record && current === dynamics) owner.track(this)
    }

    internal fun advance() {
        val clip = record.playback
        if (clip != null && !clip.paused) {
            val next = clip.atCurrentTick()
            if (next !== clip) record = record.copy(playback = next)
            if (dynamics == null && (shape is ModelShape.Animated || parts?.animated == true)) {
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
        if (!isSleeping) solids.apply(record.collision, position)
        record = record.copy(placement = record.placement.copy(position = position), motion = current.motion())
    }

    override fun close() {
        if (isClosed) return
        owner.checkThread()
        isClosed = true
        owner.remove(this)
        solids.close()
        parts = null
        listener = null
        dynamics?.close()
        if (loaded != null) owner.assets.release(record.asset)
    }
}
