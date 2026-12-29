package io.github.micheanl.rendermesh.render.material

import io.github.micheanl.rendermesh.animation.MaterialAnimation
import io.github.micheanl.rendermesh.geometry.MeshPart
import io.github.micheanl.rendermesh.render.resource.GpuResources

internal class MaterialFrames<T>(
    private val animation: MaterialAnimation,
    private val initial: T,
    private val afterRender: (Runnable) -> Unit,
    private val build: (List<MeshPart>, GpuResources) -> T,
) : AutoCloseable {
    private var revision = 0L
    private var resources: GpuResources? = null
    private var retired: GpuResources? = null
    private var closed = false
    private var value = initial

    fun current(): T {
        check(!closed) { "Material frames are closed" }
        if (revision == animation.revision) return value
        val previous = resources
        val next = if (animation.active) GpuResources() else null
        value = if (next == null) initial else next.allocate { build(animation.parts, next) }
        resources = next
        revision = animation.revision
        if (previous != null) {
            val batch = retired
            if (batch == null) {
                retired = GpuResources().apply { track(previous) }
                afterRender(::release)
            } else batch.track(previous)
        }
        return value
    }

    private fun release() {
        val batch = retired ?: return
        retired = null
        batch.close()
    }

    override fun close() {
        if (closed) return
        closed = true
        resources.use { release() }
    }
}
