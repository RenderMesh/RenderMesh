package io.github.micheanl.rendermesh.ffm

import io.github.micheanl.rendermesh.animation.Pose
import io.github.micheanl.rendermesh.animation.Skeleton
import io.github.micheanl.rendermesh.collision.Aabb
import io.github.micheanl.rendermesh.dynamics.ModelDynamics
import io.github.micheanl.rendermesh.dynamics.RigidBody
import io.github.micheanl.rendermesh.internal.storage.NativeBuffer
import io.github.micheanl.rendermesh.internal.storage.storageCleaner
import io.github.micheanl.rendermesh.simulation.CALM
import java.io.DataInputStream
import java.io.DataOutputStream
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.util.Objects
import org.joml.Matrix4x3d
import org.joml.Matrix4x3dc
import org.joml.Vector3d
import org.joml.Vector3dc
import org.joml.Vector3fc

internal class RigidWorld(dynamics: ModelDynamics, skeleton: Skeleton?, private val scale: Double) : AutoCloseable {
    val count = dynamics.bodies.size
    private val layout = skeleton?.layout
    private val origin = Matrix4x3d()
    private var poseRevision = -1L
    private var drivenPose: Pose? = null
    private val drivesPose = dynamics.bodies.any { it.bone >= 0 && it.mode != RigidBody.Mode.BONE && it.mass > 0f }
    private val joints = dynamics.joints.size
    private val memory = Buffers()
    private val cleanup = storageCleaner.register(this, memory)
    private val state: MemorySegment
    private val constraints: Int
    private val volumeData: MemorySegment
    val volumes: MemorySegment get() {
        solver?.complete()
        return volumeData
    }
    private var initialized = false
    private var solver: Solver? = null
    val isGpuAccelerated get() = solver != null

    interface Solver : AutoCloseable, Pose.Pending {
        fun update(data: MemorySegment, palette: MemorySegment, overrides: MemorySegment)
        fun impulse(index: Int, point: Vector3dc, force: Vector3dc)
    }
    private val centers: ByteBuffer
    private val transforms: ByteBuffer
    private val attachment = Matrix4x3d()
    private var packet = MemorySegment.NULL
    private var fresh = true

    init {
        try {
            require(scale.isFinite() && scale > 0.0)
            Arena.ofConfined().use { scratch ->
                val bodies = scratch.allocate(count * BODY_BYTES, 8)
                val links = scratch.allocate(joints * JOINT_BYTES, 8)
                bodies.asByteBuffer().order(LITTLE_ENDIAN).writeBodies(dynamics, skeleton)
                links.asByteBuffer().order(LITTLE_ENDIAN).writeJoints(dynamics)
                header(LAYOUT_BYTES)
                val size = prepare.invoke(bodies, links, packet, MemorySegment.NULL)
                state = memory.arena.allocate(size, 16)
                constraints = Math.toIntExact(prepare.invoke(bodies, links, packet, state))
            }
            volumeData = state.asSlice(0, count * VOLUME_BYTES).asReadOnly()
            centers = volumeData.asByteBuffer().order(LITTLE_ENDIAN)
            transforms = state.asSlice((count + 1L) * VOLUME_BYTES, count * AFFINE_BYTES.toLong())
                .asReadOnly().asByteBuffer().order(LITTLE_ENDIAN)
        } catch (failure: Throwable) {
            cleanup.clean()
            throw failure
        }
    }

    fun resident(pose: Pose?, root: Matrix4x3dc): Solver? = solver?.takeIf {
        drivenPose === pose && (pose?.revision ?: -1L) == poseRevision && origin.equals(root, 0.0)
    }

    fun sweep(seconds: Double, gravity: Vector3dc): Aabb {
        check(!fresh && solver == null)
        header(LAYOUT_BYTES)
        return sweep.query(packet, state, seconds, 0.0, 0.0, gravity, CALM)
    }

    fun checkpoint(input: DataInputStream?, output: DataOutputStream?) {
        check(!fresh && solver == null)
        header(LAYOUT_BYTES)
        checkpoint.transfer(packet, state, input, output)
    }

    fun reset() {
        checkOpen()
        fresh = true
    }

    fun position(index: Int, out: Vector3d): Vector3d {
        checkOpen()
        solver?.complete()
        return out.set(Objects.checkIndex(index, count) * VOLUME_BYTES.toInt(), centers)
    }

    fun attach(index: Int, source: Vector3dc, target: Vector3d) {
        checkOpen()
        solver?.complete()
        val offset = Objects.checkIndex(index, count) * AFFINE_BYTES
        attachment.set(offset, transforms).transformPosition(source, target)
    }

    fun impulse(index: Int, point: Vector3dc, force: Vector3dc) {
        checkOpen()
        Objects.checkIndex(index, count)
        require(point.isFinite && force.isFinite)
        solver?.let { return it.impulse(index, point, force) }
        header(IMPULSE_BYTES).putLong(index.toLong()).vector(point).vector(force)
        push.invoke(packet, MemorySegment.NULL, MemorySegment.NULL, state)
    }

    fun step(
        root: Matrix4x3dc, seconds: Double, blocks: List<Aabb>, gravity: Vector3dc,
        pose: Pose? = null,
    ) {
        val bytes = Math.addExact(FRAME_BYTES, Math.multiplyExact(blocks.size, BLOCK_BYTES))
        val frame = header(bytes)
        root.get(LAYOUT_BYTES, frame)
        frame.position(LAYOUT_BYTES + AFFINE_BYTES).vector(gravity).putDouble(seconds)
            .putInt(if (fresh) 1 else 0).putInt(constraints)
        frame.blocks(blocks)
        try {
            if (!initialized) {
                if (count > 0) solver = accelerator?.invoke(packet, state, count, layout?.data ?: MemorySegment.NULL)
                initialized = true
            }
            val device = solver
            if (drivenPose !== pose) {
                drivenPose?.detach(device)
                drivenPose = if (device != null) pose else null
            }
            if (pose != null) {
                pose.updateJoints(drivesPose, device) { palette, overrides ->
                    if (device != null) device.update(packet, palette, overrides)
                    else advance.invoke(packet, palette, overrides, state)
                }
            } else if (device != null) device.update(packet, MemorySegment.NULL, MemorySegment.NULL)
            else advance.invoke(packet, MemorySegment.NULL, MemorySegment.NULL, state)
            if (device != null) {
                origin.set(root)
                poseRevision = pose?.revision ?: -1L
            }
            fresh = false
        } catch (failure: Throwable) {
            fresh = true
            throw failure
        }
    }

    private fun checkOpen() {
        check(memory.arena.scope().isAlive) { "Rigid simulation is closed" }
    }

    private fun header(bytes: Int): ByteBuffer {
        checkOpen()
        memory.frames.data.clear()
        val buffer = memory.frames.reserve(bytes).limit(bytes)
        if (packet.byteSize() != bytes.toLong()) packet = MemorySegment.ofBuffer(buffer)
        return buffer.putInt(count).putInt(joints).putDouble(scale)
    }

    private fun ByteBuffer.writeBodies(dynamics: ModelDynamics, skeleton: Skeleton?) {
        val jointCount = skeleton?.size ?: 0
        for (body in dynamics.bodies) {
            require(body.bone in -1 until jointCount) { "Invalid rigid body bone: ${body.bone}" }
            putInt(body.group).putInt(body.excluded).putInt(body.mode.ordinal).putInt(body.shape.ordinal)
            putInt(body.bone).putFloat(body.mass).putFloat(body.damping).putFloat(body.angularDamping)
            putFloat(body.rebound).putFloat(body.friction).vector(body.size).vector(body.position).vector(body.rotation)
            if (body.bone >= 0) checkNotNull(skeleton).joints[body.bone].rest.get(this)
            position(position() + 64)
        }
        check(!hasRemaining())
    }

    private fun ByteBuffer.writeJoints(dynamics: ModelDynamics) {
        for (joint in dynamics.joints) {
            putInt(joint.first).putInt(joint.second).putInt(joint.type.ordinal)
            vector(joint.position).vector(joint.rotation).vector(joint.minTravel).vector(joint.maxTravel)
            vector(joint.minAngle).vector(joint.maxAngle).vector(joint.linearSpring).vector(joint.angularSpring)
        }
        check(!hasRemaining())
    }

    private fun ByteBuffer.vector(value: Vector3fc): ByteBuffer =
        putFloat(value.x()).putFloat(value.y()).putFloat(value.z())

    override fun close() {
        if (!memory.arena.scope().isAlive) return
        drivenPose?.detach(solver)
        drivenPose = null
        solver.use { cleanup.clean() }
    }

    private class Buffers : Runnable {
        val arena: Arena = Arena.ofShared()
        val frames = NativeBuffer()

        override fun run() {
            frames.close()
            arena.close()
        }
    }

    companion object {
        internal var accelerator: ((MemorySegment, MemorySegment, Int, MemorySegment) -> Solver?)? = null
        const val BODY_BYTES = 140L
        const val JOINT_BYTES = 108L
        const val VOLUME_BYTES = 144L
        const val AFFINE_BYTES = 96
        const val LAYOUT_BYTES = 16
        const val FRAME_BYTES = 152
        const val IMPULSE_BYTES = 72
        private val sweep = SecondarySweep("rig_sweep")
        private val checkpoint = MotionCheckpoint("rig_checkpoint")
        val prepare = Kernel("prepare_rig")
        val advance = Kernel("step_rig", true)
        val push = Kernel("push_body")
    }
}
