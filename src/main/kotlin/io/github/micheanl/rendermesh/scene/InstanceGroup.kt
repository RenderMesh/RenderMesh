package io.github.micheanl.rendermesh.scene

import com.mojang.blaze3d.systems.RenderSystem

class InstanceGroup internal constructor(
    private val batch: ModelBatch, capacity: Int,
) : AbstractList<ModelInstance>(), RandomAccess, AutoCloseable {
    private val members = ArrayList<ModelInstance>(capacity)
    private var attached = false
    private var released = false
    val isClosed get() = released || batch.isClosed

    override val size: Int get() = members.size

    override fun get(index: Int): ModelInstance = members[index]

    @PublishedApi
    internal fun create(): ModelInstance {
        check(!attached && !isClosed)
        return ModelInstance(batch, 0.0, 0.0, 0.0, this).also(members::add)
    }

    @PublishedApi
    internal fun attach() {
        check(!attached && !isClosed)
        batch.checkOpen()
        val instances = batch.instances
        instances.ensureCapacity(Math.addExact(instances.size, members.size))
        attached = true
        for (index in members.indices) instances.add(members[index])
    }

    internal fun detach(instance: ModelInstance) {
        if (members.remove(instance) && attached) batch.instances.remove(instance)
    }

    internal fun release() {
        if (released) return
        released = true
        members.clear()
        members.trimToSize()
    }

    override fun close() {
        RenderSystem.assertOnRenderThread()
        if (released) return
        if (attached && members.isNotEmpty()) batch.instances.removeIf { it.group === this }
        release()
    }
}
