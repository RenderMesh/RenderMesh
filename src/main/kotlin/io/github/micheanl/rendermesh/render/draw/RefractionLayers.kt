package io.github.micheanl.rendermesh.render.draw

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.GpuFormat
import com.mojang.renderpearl.api.commands.CommandEncoder
import com.mojang.renderpearl.api.commands.RenderPass
import com.mojang.renderpearl.api.commands.RenderPassDescriptor
import com.mojang.renderpearl.api.textures.FilterMode
import com.mojang.renderpearl.api.textures.GpuTextureView
import io.github.micheanl.rendermesh.render.lighting.DepthPass
import io.github.micheanl.rendermesh.render.lighting.DepthStream
import io.github.micheanl.rendermesh.render.lighting.WorldFrame
import io.github.micheanl.rendermesh.render.pipeline.Refraction
import io.github.micheanl.rendermesh.render.resource.GpuResources

internal class RefractionLayer(val stage: Refraction, val depth: GpuTextureView, private val closer: GpuTextureView? = null) {
    fun bind(pass: RenderPass) {
        val sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST)
        pass.setUniform("LayerDepth", depth, sampler)
        if (closer != null) pass.setUniform("CloserDepth", closer, sampler)
    }
}

internal class RefractionLayers(private val depth: DepthPass) : AutoCloseable {
    private val stream = DepthStream(depth)
    private val resources = GpuResources()
    private val single = listOf<RefractionLayer?>(null)
    private var layers = emptyList<RefractionLayer>()

    fun prepare(encoder: CommandEncoder, target: GpuTextureView): List<RefractionLayer?> {
        var count = 0
        for (i in depth.batches.indices) {
            val batch = depth.batches[i]
            count += minOf(3, batch.count) * batch.draws.refractiveLayers
            if (count >= 3) break
        }
        if (count <= 1) return single
        val width = target.getWidth(0)
        val height = target.getHeight(0)
        val front = layers.lastOrNull()?.depth
        if (layers.size != minOf(3, count) || front?.getWidth(0) != width || front.getHeight(0) != height) {
            close()
            fun attachment(name: String) = WorldFrame.attachment(name, GpuFormat.D32_FLOAT, width, height, resources)
            layers = resources.allocate {
                val first = attachment("First refractive surface")
                val next = if (count >= 3) attachment("Second refractive surface") else first
                buildList {
                    add(RefractionLayer(Refraction.BACK, next))
                    if (count >= 3) add(RefractionLayer(Refraction.MIDDLE, next, first))
                    add(RefractionLayer(Refraction.FRONT, first))
                }
            }
        }
        if (stream.prepare()) {
            var previous: GpuTextureView? = null
            for (i in layers.lastIndex downTo 1) {
                val surface = layers[i].depth
                val descriptor = RenderPassDescriptor.builder({ "Separate refractive surfaces" }, DepthPass.layout).apply {
                    withAttachment(surface, 1f)
                }.build()
                encoder.createRenderPass(descriptor).use { stream.draw(it, mode = DepthMode.REFRACTION, closer = previous) }
                previous = surface
            }
        }
        return layers
    }

    override fun close() {
        layers = emptyList()
        stream.use { resources.close() }
    }
}
