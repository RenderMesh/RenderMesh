package io.github.micheanl.rendermesh.render.lighting

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.GpuFormat
import com.mojang.renderpearl.api.commands.RenderPassDescriptor
import com.mojang.renderpearl.api.pipeline.RenderPassLayout
import com.mojang.renderpearl.api.textures.GpuTextureView
import io.github.micheanl.rendermesh.ffm.LightPlan
import io.github.micheanl.rendermesh.render.draw.DepthMode
import io.github.micheanl.rendermesh.render.resource.GpuResources
import org.joml.Vector4f

internal class ShadowAtlas(private val depth: DepthPass) : AutoCloseable {
    private val resources = GpuResources()
    private val stream = DepthStream(depth)
    private var storage: GpuTextureView? = null
    var filter: GpuTextureView? = null
        private set
    val view get() = requireNotNull(storage)

    fun prepare(plan: LightPlan) {
        val resolution = plan.resolution
        val width = resolution * plan.columns
        val height = resolution * maxOf(1, Math.ceilDiv(plan.faces, plan.columns))
        val tinted = plan.faces > 0 && depth.batches.any { it.draws.refractionLod >= 0f && it.firstVisible(true) >= 0 }
        if (storage?.getWidth(0) != width || storage?.getHeight(0) != height || tinted != (filter != null)) {
            close()
            resources.allocate {
                storage = WorldFrame.attachment("Model shadow atlas", GpuFormat.D32_FLOAT, width, height, resources)
                if (tinted) filter = WorldFrame.attachment("Shadow transmittance", GpuFormat.RGBA16_FLOAT, width, height, resources)
            }
        }
        if (!stream.prepare(plan, filter = tinted)) return
        val encoder = RenderSystem.getDevice().createCommandEncoder()
        fun render(mode: DepthMode, descriptor: RenderPassDescriptor) {
            encoder.createRenderPass(descriptor).use { pass ->
                for (i in 0 until plan.faces) {
                    val x = (i % plan.columns) * resolution
                    val y = (i / plan.columns) * resolution
                    pass.setViewport(x, y, resolution, resolution)
                    pass.enableScissor(x, y, resolution, resolution)
                    stream.draw(pass, i, mode)
                }
            }
        }
        render(DepthMode.SHADOW, RenderPassDescriptor.builder({ "Model shadow maps" }, DepthPass.layout).apply {
            withAttachment(view, 1f)
        }.build())
        filter?.let { target ->
            render(DepthMode.FILTER, RenderPassDescriptor.builder({ "Filter shadows" }, filterLayout).apply {
                withAttachment(target, clear)
                withAttachment(view)
            }.build())
        }
    }

    override fun close() {
        storage = null
        filter = null
        stream.use { resources.close() }
    }

    private companion object {
        val clear = Vector4f(1f, 1f, 1f, 0f)
        val filterLayout = RenderPassLayout.simple("Shadow transmission", GpuFormat.RGBA16_FLOAT, 1, GpuFormat.D32_FLOAT)
    }
}
