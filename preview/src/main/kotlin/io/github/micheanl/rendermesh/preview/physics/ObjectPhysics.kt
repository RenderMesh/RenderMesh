package io.github.micheanl.rendermesh.preview.physics

import io.github.micheanl.rendermesh.Model
import io.github.micheanl.rendermesh.ModelState
import io.github.micheanl.rendermesh.bootstrap.ClientEntrypoint
import io.github.micheanl.rendermesh.collision.Aabb
import io.github.micheanl.rendermesh.preview.viewport.SurfaceInstance
import io.github.micheanl.rendermesh.scene.DrawMode
import io.github.micheanl.rendermesh.scene.ModelBatch
import io.github.micheanl.rendermesh.simulation.cloth.ClothSimulation
import io.github.micheanl.rendermesh.simulation.rigid.SkeletonDynamics
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.world.phys.AABB
import org.joml.Matrix4x3d
import org.joml.Matrix4x3dc
import org.joml.Vector3d

internal class ObjectPhysics(
    model: Model, val setup: SimulationSetup, val scale: Double, mode: DrawMode,
) : AutoCloseable {
    private val rigid = if (setup.rigid && model.dynamics.bodies.isNotEmpty()) {
        SkeletonDynamics(setup.dynamics(model), model.skeleton, scale)
    } else null
    private val cloth: ClothSimulation?
    val batch: ModelBatch
    private val clock = SimulationClock()
    private val gravity = Vector3d()
    private val wind = Vector3d()
    private val lastRoot = Matrix4x3d()
    private val boxes = ArrayList<Aabb>()
    private var bounds: AABB? = null
    private var lastTick = Long.MIN_VALUE
    private var morphRevision = -1L
    private var poseRevision = -1L
    private var fresh = true
    private var single = false
    var failed = false
        private set
    val hasCloth get() = cloth != null
    val hasBodies get() = rigid != null
    val clothOnGpu get() = cloth?.isGpuAccelerated == true
    val bodiesOnGpu get() = rigid?.isGpuAccelerated == true

    init {
        try {
            val patches = setup.patches(model)
            cloth = if (patches.isEmpty()) null else ClothSimulation(model, scale, patches)
            try {
                batch = ClientEntrypoint.scene.upload(model, model.newState(cloth?.surface), mode)
            } catch (failure: Throwable) {
                cloth?.close()
                throw failure
            }
        } catch (failure: Throwable) {
            rigid?.close()
            throw failure
        }
    }

    fun reset() {
        failed = false
        fresh = true
        single = false
        poseRevision = -1L
        morphRevision = -1L
        clock.reset()
        bounds = null
    }

    fun step() { single = true }

    fun suspend() {
        if (!fresh) reset()
    }

    fun collide(level: ClientLevel, surface: SurfaceInstance, settings: SimulationSettings) {
        if (!settings.blocks) {
            boxes.clear()
            bounds = null
            return
        }
        val tick = level.gameTime
        val low = surface.min
        val high = surface.max
        val radius = settings.range
        val root = surface.pose
        val l = maxOf(low.x - .5, root.m30() - radius)
        val b = maxOf(low.y - 1.0, root.m31() - radius)
        val n = maxOf(low.z - .5, root.m32() - radius)
        val r = minOf(high.x + .5, root.m30() + radius)
        val t = minOf(high.y + .5, root.m31() + radius)
        val f = minOf(high.z + .5, root.m32() + radius)
        if (l >= r || b >= t || n >= f) {
            boxes.clear()
            bounds = null
            return
        }
        val previous = bounds
        if (previous != null && previous.minX <= l && previous.minY <= b && previous.minZ <= n &&
            previous.maxX >= r && previous.maxY >= t && previous.maxZ >= f && tick - lastTick in 0..3) return
        val region = AABB(l, b, n, r, t, f).inflate(.25)
        bounds = region
        lastTick = tick
        boxes.clear()
        for (shape in level.getBlockCollisions(null, region)) {
            shape.forAllBoxes { ax, ay, az, bx, by, bz -> boxes.add(Aabb(ax, ay, az, bx, by, bz)) }
        }
    }

    fun update(source: ModelState, root: Matrix4x3dc, settings: SimulationSettings, paused: Boolean, now: Long) {
        if (failed) return
        val moved = !lastRoot.equals(root, 1e-9)
        val dt = clock.advance(now, settings.speed, paused || settings.paused, single)
        val pose = source.pose
        val morphs = source.morphs
        if (settings.paused && !fresh && !single && !moved) return
        val frozen = paused || settings.paused
        if (!fresh && !single && dt == 0.0 && !moved && (!frozen ||
            (pose?.revision ?: -1L) == poseRevision && (morphs?.revision ?: -1L) == morphRevision)) return
        val state = batch.state
        if (fresh || frozen && !single && (moved || (pose?.revision ?: -1L) != poseRevision)) {
            rigid?.reset()
            cloth?.reset()
        }
        if (pose != null && poseRevision != pose.revision) {
            checkNotNull(state.pose).copyFrom(pose)
            poseRevision = pose.revision
        }
        if (morphs != null && morphRevision != morphs.revision) {
            val target = checkNotNull(state.morphs)
            for (i in morphs.targets.indices) target[i] = morphs[i]
            morphRevision = morphs.revision
        }
        val seconds = if (fresh && !single) 0.0 else dt
        gravity.set(0.0, settings.gravity, 0.0)
        wind.set(settings.windX, settings.windY, settings.windZ)
        rigid?.update(state.pose, root, seconds, boxes, gravity)
        cloth?.update(root, seconds, state.pose, state.morphs, rigid, boxes, wind, gravity)
        lastRoot.set(root)
        single = false
        fresh = false
    }

    fun disable() {
        failed = true
        clock.reset()
    }

    override fun close() {
        try { batch.close() } finally {
            try { cloth?.close() } finally { rigid?.close() }
        }
    }
}
