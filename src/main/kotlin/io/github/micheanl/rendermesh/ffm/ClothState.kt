package io.github.micheanl.rendermesh.ffm

import io.github.micheanl.rendermesh.collision.Aabb
import io.github.micheanl.rendermesh.geometry.DynamicSurface
import io.github.micheanl.rendermesh.internal.storage.NativeBuffer
import io.github.micheanl.rendermesh.internal.storage.storageCleaner
import io.github.micheanl.rendermesh.simulation.cloth.ClothTopology
import java.io.DataInputStream
import java.io.DataOutputStream
import java.lang.foreign.MemorySegment
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import org.joml.Matrix4x3dc
import org.joml.Vector3d
import org.joml.Vector3dc

internal class ClothColliders : AutoCloseable {
    private val buffer = NativeBuffer()
    private val cleanup = storageCleaner.register(this, buffer::close)
    var bodies = 0
        private set
    var data: MemorySegment = MemorySegment.NULL
        private set

    var rig: RigidWorld.Solver? = null
        private set
    var linkedBodies = 0
        private set

    fun collect(rigid: RigidWorld?, blocks: List<Aabb>, device: RigidWorld.Solver?) {
        rig = device
        linkedBodies = if (device == null) 0 else checkNotNull(rigid).count
        bodies = if (device == null) rigid?.count ?: 0 else 0
        val volumes = if (bodies == 0) MemorySegment.NULL else checkNotNull(rigid).volumes
        if (blocks.isEmpty()) {
            data = volumes
            return
        }
        val bytes = Math.addExact(Math.toIntExact(volumes.byteSize()), Math.multiplyExact(blocks.size, BLOCK_BYTES))
        buffer.data.clear()
        val target = buffer.reserve(bytes).limit(bytes)
        data = MemorySegment.ofBuffer(target)
        if (bodies > 0) {
            MemorySegment.copy(volumes, 0, data, 0, volumes.byteSize())
            target.position(volumes.byteSize().toInt())
        }
        target.blocks(blocks)
    }

    override fun close() = cleanup.clean()
}

internal class ClothState(mesh: ClothTopology, scale: Double, private val region: DynamicSurface.Region) {
    private val flags = if (mesh.patch.rope) ROPE else 0
    val layout = region.allocate(HEADER + mesh.triangles.size * Int.SIZE_BYTES.toLong())
    private val frame = layout.asByteBuffer().order(LITTLE_ENDIAN)
    val state: MemorySegment
    val points: MemorySegment
    private val particles: ByteBuffer
    private var previousDt = 0.0
    private val margin = mesh.patch.margin.toDouble()

    init {
        val patch = mesh.patch
        val count = mesh.particles.size
        val group = 1 shl patch.group
        frame.putInt(count).putInt(patch.iterations.coerceIn(1, 16)).putInt(group).putInt(patch.excluded)
        frame.putInt(FLAGS, flags)
        frame.position(PARAMETERS)
            .putDouble(1.0 - patch.damping.toDouble().coerceIn(0.0, 1.0))
            .putDouble(patch.drag.toDouble().coerceIn(0.0, 1.0))
            .putDouble(patch.lift.toDouble().coerceIn(0.0, 1.0))
            .putDouble(patch.friction.toDouble().coerceAtLeast(0.0))
            .putDouble(scale).putDouble(count / maxOf(patch.mass.toDouble(), 1e-6)).putDouble(patch.margin.toDouble())
        frame.position(HEADER - 8).putFloat(patch.stretch).putFloat(patch.bend)
        frame.asIntBuffer().put(mesh.triangles)
        val particleBytes = Math.multiplyExact(count, PARTICLE_BYTES).toLong()
        val cellBytes = if (patch.margin > 0f && patch.excluded and group == 0) count * CELL_BYTES else 0L
        val maxLinks = if (patch.rope) count * 2L else mesh.triangles.size.toLong()
        val storage = region.allocate(particleBytes + cellBytes + maxLinks * LINK_BYTES)
        points = storage.asSlice(0, particleBytes)
        particles = points.asByteBuffer().order(LITTLE_ENDIAN)
        for (i in mesh.particles.indices) {
            val p = mesh.particles[i]
            particles.position(i * PARTICLE_BYTES).vector(p.rest).putLong(if (p.pinned) 1L else 0L)
        }
        val links = storage.asSlice(particleBytes, maxLinks * LINK_BYTES)
        val linkCount = build.invoke(layout, points, MemorySegment.NULL, links)
        state = storage.asSlice(0, particleBytes + linkCount * LINK_BYTES + cellBytes)
    }

    fun sweep(seconds: Double, gravity: Vector3dc, wind: Vector3dc): Aabb =
        sweep.query(MemorySegment.NULL, points, seconds, previousDt, margin, gravity, wind)

    fun checkpoint(input: DataInputStream?, output: DataOutputStream?) {
        if (input != null) {
            val step = input.readDouble()
            require(step in 0.0..1.0)
            previousDt = step
        } else checkNotNull(output).writeDouble(previousDt)
        checkpoint.transfer(MemorySegment.NULL, points, input, output)
    }

    fun target(i: Int, point: Vector3dc) {
        point.get(i * PARTICLE_BYTES + TARGET, particles)
    }

    fun position(i: Int, out: Vector3d): Vector3d = out.set(i * PARTICLE_BYTES + POSITION, particles)

    fun update(
        dt: Double, steps: Int, reset: Boolean, inverse: Matrix4x3dc, colliders: ClothColliders,
        gravity: Vector3dc, wind: Vector3dc, resident: Boolean,
    ) {
        val mode = if (reset) flags or RESET else flags
        frame.position(BODIES).putInt(colliders.bodies).putInt(mode).putInt(steps).putInt(colliders.linkedBodies)
        frame.position(TIME).putDouble(dt).putDouble(previousDt).vector(gravity).vector(wind)
        inverse.get(frame.position(), frame)
        if (!resident) {
            val extent = step.invoke(layout, colliders.data, state, region.data)
            region.complete(Double.fromBits(extent))
        }
        if (steps > 0 || reset) previousDt = dt
    }

    private companion object {
        const val HEADER = 256
        const val PARTICLE_BYTES = 128
        const val LINK_BYTES = 32L
        const val CELL_BYTES = 20L
        const val BODIES = 16
        const val FLAGS = 20
        const val PARAMETERS = 32
        const val TIME = 88
        const val TARGET = 32
        const val POSITION = 56
        const val ROPE = 1
        const val RESET = 2
        val sweep = SecondarySweep("cloth_sweep")
        val checkpoint = MotionCheckpoint("cloth_checkpoint")
        val build = Kernel("build_constraints")
        val step = Kernel("step_cloth", true)
    }
}
