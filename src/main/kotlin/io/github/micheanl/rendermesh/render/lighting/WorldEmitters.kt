package io.github.micheanl.rendermesh.render.lighting

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.buffers.GpuBuffer
import com.mojang.renderpearl.api.commands.CommandEncoder
import com.mojang.renderpearl.api.commands.RenderPass
import io.github.micheanl.rendermesh.ffm.EmitterPlan
import io.github.micheanl.rendermesh.render.resource.GpuResources
import io.github.micheanl.rendermesh.render.resource.UploadStream
import io.github.micheanl.rendermesh.scene.ModelBatch

internal class WorldEmitters(private val depth: DepthPass) : AutoCloseable {
    private val resources = GpuResources()
    private val batches = depth.batches
    private var plan: EmitterPlan? = null
    private val stream = UploadStream.texels("Emitting instances")
    private val profiles = ArrayList<GeometryRevision>()
    private var capture: EmissionCapture? = null
    private var atlas: GpuBuffer? = null
    private var slots = 0
    val active get() = plan != null
    val shared get() = checkNotNull(plan).shared
    var stable = false
        private set

    fun release(batch: ModelBatch) {
        for (i in profiles.indices) profiles[i].release(batch)
    }

    fun prepare(encoder: CommandEncoder): Boolean {
        val scene = depth.instances
        if (scene.emitters == 0) {
            if (active) close()
            return false
        }
        val pass = plan ?: EmitterPlan().also { plan = it }
        val limits = RenderSystem.getDevice().deviceInfo.limits()
        val data = pass.execute(scene, limits.maxTexelBufferElements())
        if (!data.hasRemaining()) return false
        stable = pass.cacheable && !pass.changed
        reserve(pass.count)
        val rasterizer = checkNotNull(capture)
        val table = checkNotNull(atlas)
        for (slot in 0 until pass.count) {
            val batch = batches[pass.batch(slot)]
            profiles[slot].refresh(batch) {
                stable = false
                rasterizer.update(encoder, batch, pass.views(slot), table, slot)
            }
        }
        if (pass.changed) stream.upload(data)
        return true
    }

    private fun reserve(count: Int) {
        if (slots < count) {
            val device = RenderSystem.getDevice()
            val limit = device.deviceInfo.limits().maxTexelBufferElements()
            val next = minOf(maxOf(4, count, slots * 2), limit / EmissionCapture.TEXELS)
            require(count <= next)
            val texels = Math.multiplyExact(next, EmissionCapture.TEXELS)
            val usage = GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER or GpuBuffer.USAGE_COPY_DST
            val buffer = device.createBuffer({ "Emission profiles" }, usage, texels * 16L)
            atlas?.close()
            atlas = buffer
            slots = next
            profiles.clear()
        }
        while (profiles.size < count) profiles.add(GeometryRevision())
        if (profiles.size > count) profiles.subList(count, profiles.size).clear()
        if (capture == null) capture = resources.allocate { EmissionCapture(resources, depth) }
    }

    fun bind(pass: RenderPass) {
        pass.setUniform("EmissionProfiles", checkNotNull(atlas))
        pass.setUniform("EmittingInstances", stream.current)
    }

    override fun close() {
        profiles.clear()
        stable = false
        slots = 0
        capture = null
        val previous = plan
        plan = null
        previous.use { atlas.use { stream.use { resources.close() } } }
        atlas = null
    }
}
