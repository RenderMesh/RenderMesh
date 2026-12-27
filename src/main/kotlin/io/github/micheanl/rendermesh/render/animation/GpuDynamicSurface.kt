package io.github.micheanl.rendermesh.render.animation

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.buffers.GpuBuffer
import com.mojang.renderpearl.api.commands.RenderPass
import io.github.micheanl.rendermesh.render.resource.GpuResources
import io.github.micheanl.rendermesh.render.backend.compute.GpuCloth
import io.github.micheanl.rendermesh.geometry.DynamicSurface

internal class GpuDynamicSurface(val data: DynamicSurface, resources: GpuResources) {
    private val mapping: GpuBuffer
    private val vertices by lazy(LazyThreadSafetyMode.NONE) {
        AnimationBuffer(resources, "Dynamic surface", data.vertexBytes)
    }
    private var revision = -1L

    init {
        val device = RenderSystem.getDevice()
        val limit = device.deviceInfo.limits().maxTexelBufferElements()
        require(data.vertexCount in 1..limit && data.size in 1..limit)
        val usage = GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER
        mapping = resources.track(device.createBuffer({ "Surface vertex indices" }, usage, data.mappingView()))
    }

    fun prepare() {
        check(!data.isClosed) { "Surface is closed" }
        if (revision == data.revision) return
        check(data.revision > 0) { "Publish the dynamic surface before drawing" }
        val gpu = data.resident as? GpuCloth
        if (gpu != null) gpu.flush() else vertices.upload(data::copyVertices)
        revision = data.revision
    }

    fun bind(pass: RenderPass) {
        pass.setUniform("SurfaceIndices", mapping)
        pass.setUniform("SurfaceVertices", (data.resident as? GpuCloth)?.vertices ?: vertices.current)
    }
}
