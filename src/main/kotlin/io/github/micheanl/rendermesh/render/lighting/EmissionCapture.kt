package io.github.micheanl.rendermesh.render.lighting

import com.mojang.blaze3d.pipeline.RenderPipeline
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.GpuFormat
import com.mojang.renderpearl.api.buffers.GpuBuffer
import com.mojang.renderpearl.api.commands.CommandEncoder
import com.mojang.renderpearl.api.commands.RenderPassDescriptor
import com.mojang.renderpearl.api.pipeline.ColorTargetState
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology
import com.mojang.renderpearl.api.pipeline.RenderPassLayout
import com.mojang.renderpearl.api.textures.FilterMode
import com.mojang.renderpearl.api.textures.GpuTexture
import com.mojang.renderpearl.api.textures.GpuTextureView
import io.github.micheanl.rendermesh.render.pipeline.ShaderAssets
import io.github.micheanl.rendermesh.render.resource.GpuResources
import io.github.micheanl.rendermesh.scene.ModelBatch
import java.nio.ByteBuffer
import net.minecraft.client.renderer.BindGroupLayouts
import org.joml.Vector4f
import org.lwjgl.system.MemoryStack

internal class EmissionCapture(resources: GpuResources, private val depth: DepthPass) {
    private val device = RenderSystem.getDevice()
    private val color = WorldFrame.attachment("Emission views", GpuFormat.RGBA16_FLOAT, SIZE * FACES, SIZE, resources)
    private val distance = WorldFrame.attachment("Emission depth", GpuFormat.D32_FLOAT, SIZE * FACES, SIZE, resources)
    private val moments = WorldFrame.attachment("Emission moments", FORMAT, BLOCK * TEXELS, BLOCK, resources)
    private val output = resources.track(device.createTexture("Emission profile",
        GpuTexture.USAGE_RENDER_ATTACHMENT or GpuTexture.USAGE_COPY_SRC, FORMAT, TEXELS, 1, 1, 1))
    private val view = resources.track(device.createTextureView(output))
    private val capture = RenderPassDescriptor.builder({ "Measure emissive surfaces" }, WorldFrame.emissionLayout).apply {
        withAttachment(color, Vector4f())
        withAttachment(distance, 1f)
    }.build()

    fun update(encoder: CommandEncoder, batch: ModelBatch, views: ByteBuffer, buffer: GpuBuffer, index: Int) {
        val mesh = batch.mesh
        if (batch.count == 0) {
            batch.cachedPose = mesh.preparePose(1)
            mesh.dynamic?.prepare()
        }
        MemoryStack.stackPush().use { stack ->
            val constants = stack.malloc(96)
            encoder.createRenderPass(capture).use { pass ->
                for (face in 0 until FACES) {
                    constants.clear().put(0, views, face * 64, 64)
                    pass.setViewport(face * SIZE, 0, SIZE, SIZE)
                    pass.enableScissor(face * SIZE, 0, SIZE, SIZE)
                    depth.captureEmitter(pass, batch, constants)
                }
            }
        }
        reduce(encoder, color, moments, measure)
        reduce(encoder, moments, view, integrate)
        encoder.copyTextureToBuffer(output, buffer, index.toLong() * TEXELS * 16, 0)
    }

    private fun reduce(encoder: CommandEncoder, input: GpuTextureView, output: GpuTextureView, pipeline: RenderPipeline) {
        encoder.createRenderPass({ "Reduce emission" }, layout, output).use { pass ->
            pass.setPipeline(RenderSystem.getCompiledPipeline(pipeline, pass.activeSubpass()))
            pass.setUniform("Sampler0", input, RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST))
            pass.draw(3, 1, 0, 0)
        }
    }

    companion object {
        private const val FACES = 6
        private const val BLOCK = 8
        private const val SIZE = BLOCK * BLOCK
        const val TEXELS = FACES * 2
        private val FORMAT = GpuFormat.RGBA32_FLOAT
        private val layout = RenderPassLayout.simple("Emission profile", FORMAT, 1)
        private val measure = pipeline(false)
        private val integrate = pipeline(true)

        private fun pipeline(sum: Boolean) = RenderPipeline.builder().apply {
            withLocation(ShaderAssets.id(if (sum) "world/emission_sum" else "world/emission_moments"))
            withVertexShader(ShaderAssets.id("core/fullscreen"))
            withFragmentShader(ShaderAssets.id("core/emission_moments"))
            withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
            withCull(false)
            withColorTargetState(ColorTargetState.DEFAULT)
            withShaderDefine("BLOCK", BLOCK)
            if (sum) withShaderDefine("INTEGRATE")
            withBindGroupLayout(BindGroupLayouts.SAMPLER0)
        }.build()
    }
}
