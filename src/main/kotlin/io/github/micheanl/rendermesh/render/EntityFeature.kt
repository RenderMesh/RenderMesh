package io.github.micheanl.rendermesh.render

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.commands.RenderPass
import com.mojang.renderpearl.api.textures.GpuTextureView
import io.github.micheanl.rendermesh.compat.InstanceBinding
import io.github.micheanl.rendermesh.compat.LayerBinding
import net.fabricmc.fabric.api.client.rendering.v1.FeatureRendererRegistry
import net.minecraft.client.renderer.StagedVertexBuffer.ExecuteInfo
import net.minecraft.client.renderer.feature.FeatureFrameContext
import net.minecraft.client.renderer.feature.FeatureRenderer
import net.minecraft.client.renderer.feature.FeatureRendererType
import net.minecraft.client.renderer.feature.submit.TranslucentSubmit
import net.minecraft.client.renderer.oit.OitStage
import net.minecraft.client.renderer.rendertype.PreparedRenderType
import net.minecraft.client.renderer.rendertype.RenderType
import org.joml.Matrix4fc

internal class EntityFeature private constructor() : FeatureRenderer<EntityFeature.Draw> {
    class Draw(
        val type: RenderType, val pose: Matrix4fc, val buffers: ExecuteInfo, private val distance: Float,
        val instances: EntityInstances? = null, val probe: InstanceBinding.Probe? = null,
        val layers: GpuTextureView? = null,
    ) : TranslucentSubmit {
        lateinit var prepared: PreparedRenderType
        override fun distanceToCameraSq() = distance
        override fun featureType() = TYPE
    }

    override fun prepareGroup(context: FeatureFrameContext, submits: List<Draw>, ordered: Boolean) {
        val stack = RenderSystem.getModelViewStack()
        for (i in submits.indices) {
            val draw = submits[i]
            stack.pushMatrix()
            try {
                val instances = draw.instances
                if (instances == null) stack.mul(draw.pose)
                else stack.set(0, instances.prepare(stack))
                draw.prepared = draw.type.prepare()
            } finally {
                stack.popMatrix()
            }
        }
    }

    override fun executeGroup(
        context: FeatureFrameContext, stage: OitStage?, pass: RenderPass, group: Int, submits: List<Draw>, ordered: Boolean,
    ) {
        for (i in submits.indices) {
            val draw = submits[i]
            if (draw.buffers.vertexBuffer().isClosed) continue
            val instances = draw.instances
            val layers = draw.layers
            if (layers != null) {
                LayerBinding.draw(layers, draw.prepared) { draw.prepared.drawFromBuffer(draw.buffers, pass) }
                continue
            }
            val probe = draw.probe
            if (probe != null && stage == null) {
                if (InstanceBinding.draw(null, 1) { draw.prepared.drawFromBuffer(draw.buffers, pass) }) probe.confirm()
                continue
            }
            if (instances != null && stage == null) {
                val issued = InstanceBinding.draw(instances.texture, instances.count, instances.atlas?.texture) {
                    draw.prepared.drawFromBuffer(draw.buffers, pass)
                }
                if (issued) continue
            } else {
                draw.execute(draw.prepared, pass, stage)
            }
            if (instances != null) draw.repeatInstances(instances, pass, stage)
        }
    }

    private fun Draw.repeatInstances(instances: EntityInstances, pass: RenderPass, stage: OitStage?) {
        val stack = RenderSystem.getModelViewStack()
        val matrices = instances.matrices
        stack.pushMatrix()
        try {
            for (i in 1 until instances.count) {
                stack.set(i * instances.stride, matrices)
                execute(type.prepare(), pass, stage)
            }
        } finally {
            stack.popMatrix()
        }
    }

    private fun Draw.execute(type: PreparedRenderType, pass: RenderPass, stage: OitStage?) {
        if (stage == null) type.drawFromBuffer(buffers, pass)
        else type.drawFromBufferOit(buffers, stage, pass)
    }

    companion object {
        private val TYPE = FeatureRendererType.create<Draw>("rendermesh:entity")

        fun register() = FeatureRendererRegistry.register(TYPE, ::EntityFeature)
    }
}
