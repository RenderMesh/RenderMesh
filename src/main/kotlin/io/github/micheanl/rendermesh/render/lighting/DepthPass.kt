package io.github.micheanl.rendermesh.render.lighting

import com.mojang.blaze3d.pipeline.RenderPipeline
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.GpuFormat
import com.mojang.renderpearl.api.buffers.GpuBufferSlice
import com.mojang.renderpearl.api.commands.RenderPass
import com.mojang.renderpearl.api.pipeline.RenderPassLayout
import io.github.micheanl.rendermesh.ffm.DepthPlan
import io.github.micheanl.rendermesh.ffm.InstancePlan
import io.github.micheanl.rendermesh.render.draw.DrawList
import io.github.micheanl.rendermesh.scene.InstanceStream
import io.github.micheanl.rendermesh.scene.ModelBatch
import java.nio.ByteBuffer
import org.lwjgl.system.MemoryStack

internal class DepthPass(val batches: List<ModelBatch>, val instances: InstancePlan) {
    private var bound: RenderPipeline? = null
    private var first = true
    val hasEmitters get() = batches.any { it.count > 0 && it.draws.emits }

    fun draw(
        pass: RenderPass, plan: DepthPlan, rows: GpuBufferSlice?, face: Int, shadows: Boolean, glow: Boolean,
    ) {
        bound = null
        MemoryStack.stackPush().use { stack ->
            val constants = stack.malloc(96)
            for (i in batches.indices) {
                val count = plan.count(face, i)
                if (count == 0) continue
                val batch = batches[i]
                val draws = batch.draws.depth(shadows, glow)
                val offset = plan.first(face, i) * InstanceStream.STRIDE
                first = true
                val clips = if (count == 1) {
                    constants.clear().put(0, plan.transforms, offset, 64)
                    null
                } else {
                    checkNotNull(rows).slice(offset.toLong(), count * InstanceStream.STRIDE.toLong())
                }
                submit(pass, batch, draws, constants, glow, clips, count)
            }
        }
    }

    fun captureEmitter(pass: RenderPass, batch: ModelBatch, constants: ByteBuffer) {
        first = true
        bound = null
        submit(pass, batch, batch.draws.emissionGeometry, constants, true, null, 1)
    }

    private fun submit(
        pass: RenderPass, batch: ModelBatch, draws: List<DrawList.Draw>, constants: ByteBuffer,
        glow: Boolean, clips: GpuBufferSlice?, count: Int,
    ) {
        val mesh = batch.mesh
        val pose = batch.cachedPose
        val skin = mesh.skin?.takeIf { pose == null && it.active }
        for (k in draws.indices) {
            val draw = draws[k]
            val material = draw.surface
            val morphs = mesh.morphs?.takeIf { pose == null && it.affects(draw.morphs) }
            val base = if (skin == null) material.rigid else material.animated
            val deformed = if (pose == null) base.withMorphs(morphs) else base.displaced
            val variants = if (material.blended) deformed.coverage else deformed
            val source = if (glow) material.emitter else null
            val pipeline = variants.depth(clips != null, glow, source != null, source?.secondary == true)
            if (first || bound !== pipeline) {
                if (bound !== pipeline) pass.setPipeline(RenderSystem.getCompiledPipeline(pipeline, pass.activeSubpass()))
                pass.setVertexBuffer(0, mesh.vertices)
                if (clips != null) pass.setVertexBuffer(1, clips)
                mesh.indices?.let { pass.setIndexBuffer(it, mesh.indexType) }
                skin?.bind(pass)
                pose?.bind(pass, false, false)
                morphs?.bind(pass, false)
                mesh.dynamic?.bind(pass)
                if (source?.secondary == true) pass.setUniform("SecondaryUv", requireNotNull(mesh.secondaryUv))
                bound = pipeline
                first = false
            }
            constants.clear().position(if (clips == null) 64 else 0)
            if (variants.masked || source != null) {
                material.view?.let { pass.setUniform("Sampler0", it, material.sampler) }
                material.transform.writeMask(constants)
            }
            source?.bind(pass)
            if (constants.position() > 0) pass.pushConstants(constants.flip())
            if (mesh.indices == null) pass.draw(draw.size, count, draw.first, 0)
            else pass.drawIndexed(draw.size, count, draw.first, 0, 0)
        }
    }

    companion object {
        val layout: RenderPassLayout = RenderPassLayout.builder("Model depth").apply {
            val depth = withAttachment(GpuFormat.D32_FLOAT)
            withSubpass("Geometry").withDepthAttachment(depth)
        }.build()
    }
}
