package io.github.micheanl.rendermesh.render.lighting

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.GpuFormat
import com.mojang.renderpearl.api.commands.RenderPassDescriptor
import com.mojang.renderpearl.api.textures.GpuTexture
import com.mojang.renderpearl.api.textures.GpuTextureView
import io.github.micheanl.rendermesh.ffm.LightPlan
import io.github.micheanl.rendermesh.render.resource.GpuResources

internal class ShadowAtlas(depth: DepthPass) : AutoCloseable {
    private val resources = GpuResources()
    private val stream = DepthStream(depth)
    private var storage: GpuTextureView? = null
    val view get() = requireNotNull(storage)

    fun prepare(plan: LightPlan) {
        val count = plan.faces
        val columns = plan.columns
        val resolution = plan.resolution
        val rows = maxOf(1, Math.ceilDiv(count, columns))
        val device = RenderSystem.getDevice()
        val width = resolution * columns
        val height = resolution * rows
        if (storage?.getWidth(0) != width || storage?.getHeight(0) != height) {
            close()
            storage = resources.allocate {
                val usage = GpuTexture.USAGE_RENDER_ATTACHMENT or GpuTexture.USAGE_TEXTURE_BINDING
                val texture = resources.track(device.createTexture("Model shadow atlas", usage, GpuFormat.D32_FLOAT, width, height, 1, 1))
                resources.track(device.createTextureView(texture))
            }
        }
        if (!stream.prepare(plan)) return
        val render = RenderPassDescriptor.builder({ "Model shadow maps" }, DepthPass.layout).apply {
            withAttachment(view, 1f)
        }.build()
        device.createCommandEncoder().createRenderPass(render).use { pass ->
            for (i in 0 until count) {
                val x = (i % columns) * resolution
                val y = (i / columns) * resolution
                pass.setViewport(x, y, resolution, resolution)
                pass.enableScissor(x, y, resolution, resolution)
                stream.draw(pass, i)
            }
        }
    }

    override fun close() {
        storage = null
        stream.use { resources.close() }
    }
}
