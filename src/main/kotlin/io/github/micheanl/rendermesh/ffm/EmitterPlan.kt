package io.github.micheanl.rendermesh.ffm

import io.github.micheanl.rendermesh.internal.storage.NativeBuffer
import java.lang.foreign.MemorySegment
import java.nio.ByteBuffer

internal class EmitterPlan : AutoCloseable {
    private val profiles = NativeBuffer()
    private val output = NativeBuffer()
    private val views = NativeBuffer()
    val count get() = profiles.data.getInt(4)
    val changed get() = profiles.data.getInt(12) and 1 != 0
    val shared get() = profiles.data.getInt(12) and 2 != 0
    val cacheable get() = profiles.data.getInt(12) and 4 != 0

    fun execute(scene: InstancePlan, texels: Int): ByteBuffer {
        val size = Math.addExact(HEADER, Math.multiplyExact(scene.emitters, PROFILE_BYTES))
        profiles.data.clear()
        val state = profiles.reserve(size).limit(size).putInt(0, texels)
        return prepare.generate(scene.input, scene.parameters, state.segment(), output)
    }

    fun batch(slot: Int) = profiles.data.getInt(HEADER + slot * PROFILE_BYTES)

    fun views(slot: Int): ByteBuffer {
        val profile = profiles.data.segment().asSlice(HEADER.toLong() + slot * PROFILE_BYTES, PROFILE_BYTES.toLong())
        val matrices = views.reserve(6 * 64).limit(6 * 64)
        capture.invoke(profile, MemorySegment.NULL, MemorySegment.NULL, matrices.segment())
        return matrices
    }

    override fun close() {
        profiles.use { views.use { output.close() } }
    }

    private companion object {
        const val HEADER = 16
        const val PROFILE_BYTES = 24
        val prepare = Kernel("plan_emitters", true)
        val capture = Kernel("emission_views")
    }
}
