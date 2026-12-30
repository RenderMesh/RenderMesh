package io.github.micheanl.rendermesh.world.sync

import io.github.micheanl.rendermesh.ffm.WorldBuffers
import io.github.micheanl.rendermesh.ffm.WorldKernel
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.network.VarInt

internal class PoseDelta private constructor(val expanded: Int, private val bytes: ByteArray) {
    val bytesOnWire get() = bytes.size + VarInt.getByteSize(expanded) +
        VarInt.getByteSize(bytes.size)

    fun write(out: FriendlyByteBuf) {
        out.writeVarInt(expanded)
        out.writeByteArray(bytes)
    }

    fun apply(base: Deformation): Deformation {
        require(base.length == expanded) { "Deformation base size changed" }
        val scratch = WorldBuffers.current()
        val patch = scratch.buffer(1, bytes.size).put(bytes)
        val buffer = applyPatch(scratch.copy(0, base), patch, null, scratch.buffer(3, expanded))
        return fromBytes(buffer, base.joints.size, base.particles.size)
    }

    override fun equals(other: Any?) = other is PoseDelta && expanded == other.expanded && bytes.contentEquals(other.bytes)
    override fun hashCode() = 31 * expanded + bytes.contentHashCode()

    companion object {
        private val encode = WorldKernel("world_delta")
        private val applyPatch = WorldKernel("world_apply")
        private const val MAX_BYTES = (MAX_JOINTS * JOINT_VALUES + MAX_PARTICLES * PARTICLE_VALUES) * 4

        private fun WorldBuffers.copy(index: Int, state: Deformation): ByteBuffer {
            val buffer = buffer(index, state.length)
            buffer.asFloatBuffer().put(state.joints)
            buffer.position(state.joints.size * 4).asIntBuffer().put(state.particles)
            return buffer.rewind()
        }

        private fun fromBytes(buffer: ByteBuffer, jointValues: Int, particleValues: Int): Deformation {
            val joints = FloatArray(jointValues)
            val cloth = IntArray(particleValues)
            buffer.asFloatBuffer().get(joints)
            buffer.position(jointValues * 4).asIntBuffer().get(cloth)
            return Deformation(joints, cloth)
        }

        fun writeFull(out: FriendlyByteBuf, state: Deformation) {
            out.writeVarInt(state.joints.size / JOINT_VALUES)
            out.writeVarInt(state.particles.size / PARTICLE_VALUES)
            out.writeBytes(WorldBuffers.current().copy(0, state))
        }

        fun readFull(input: FriendlyByteBuf): Deformation {
            val jointCount = input.readVarInt()
            val particleCount = input.readVarInt()
            require(jointCount in 0..MAX_JOINTS && particleCount in 0..MAX_PARTICLES)
            val joints = jointCount * JOINT_VALUES
            val particles = particleCount * PARTICLE_VALUES
            val buffer = input.readSlice((joints + particles) * 4).nioBuffer().order(LITTLE_ENDIAN)
            return fromBytes(buffer, joints, particles)
        }

        fun between(before: Deformation, after: Deformation): PoseDelta? {
            val n = after.length
            if (before.joints.size != after.joints.size || before.length != n || n < 12) return null
            val scratch = WorldBuffers.current()
            val data = encode(scratch.copy(0, before), scratch.copy(1, after), null, scratch.buffer(3, n))
            if (data.remaining() == 0 || data.remaining() + 4 >= n) return null
            return PoseDelta(n, ByteArray(data.remaining()).also { data.get(it) })
        }

        fun read(input: FriendlyByteBuf): PoseDelta {
            val expanded = input.readVarInt()
            require(expanded in 12..MAX_BYTES && expanded % 4 == 0)
            val bytes = input.readByteArray(expanded - 1)
            require(bytes.size >= 8 && bytes.size % 4 == 0)
            return PoseDelta(expanded, bytes)
        }
    }
}
