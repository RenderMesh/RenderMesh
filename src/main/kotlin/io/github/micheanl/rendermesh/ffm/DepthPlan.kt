package io.github.micheanl.rendermesh.ffm

import io.github.micheanl.rendermesh.internal.storage.NativeBuffer

internal class DepthPlan : AutoCloseable {
    private val state = NativeBuffer()
    private val matrices = NativeBuffer()
    private var batches = 0
    private var offset = 0
    val instanced get() = state.data.getInt(8) != 0
    val transforms get() = matrices.data

    fun prepare(scene: InstancePlan, lights: LightPlan?, dirty: Boolean): Boolean {
        val faces = lights?.faces ?: 0
        val start = 16 + faces * LightPlan.FACE_BYTES
        val count = scene.batchCount
        val size = Math.addExact(start, Math.multiplyExact(count, maxOf(1, faces) * 8))
        state.data.clear()
        val result = state.reserve(size).limit(size)
        val changed = dirty || batches != count || offset != start
        result.putInt(0, faces).putInt(4, if (changed) 1 else 0)
        lights?.writeFaces(result)
        prepare.generate(scene.input, scene.parameters, result.segment(), matrices)
        offset = start
        batches = count
        return result.getInt(4) != 0
    }

    private fun index(face: Int, batch: Int) = offset + (face * batches + batch) * 8
    fun first(face: Int, batch: Int) = state.data.getInt(index(face, batch))
    fun count(face: Int, batch: Int) = state.data.getInt(index(face, batch) + 4)

    override fun close() {
        state.use { matrices.close() }
    }

    private companion object {
        val prepare = Kernel("plan_depth", true)
    }
}
