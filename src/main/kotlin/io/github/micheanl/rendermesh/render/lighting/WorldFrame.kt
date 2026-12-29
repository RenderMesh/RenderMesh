package io.github.micheanl.rendermesh.render.lighting

import com.mojang.blaze3d.pipeline.RenderPipeline
import io.github.micheanl.rendermesh.render.pipeline.SceneTarget
import io.github.micheanl.rendermesh.render.pipeline.SceneEncoding
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.GpuFormat
import com.mojang.renderpearl.api.commands.CommandEncoder
import com.mojang.renderpearl.api.commands.RenderPass
import com.mojang.renderpearl.api.commands.RenderPassDescriptor
import com.mojang.renderpearl.api.pipeline.BindGroupLayout
import com.mojang.renderpearl.api.pipeline.ColorTargetState
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology
import com.mojang.renderpearl.api.pipeline.RenderPassLayout
import com.mojang.renderpearl.api.pipeline.UniformType
import com.mojang.renderpearl.api.textures.FilterMode
import com.mojang.renderpearl.api.textures.GpuTexture
import com.mojang.renderpearl.api.textures.GpuTextureView
import io.github.micheanl.rendermesh.ffm.SkyPlan
import io.github.micheanl.rendermesh.render.pipeline.ShaderAssets
import io.github.micheanl.rendermesh.render.resource.GpuResources
import java.util.Optional
import org.joml.Vector4f

internal class WorldFrame(geometry: DepthPass) : AutoCloseable {
    private val resources = GpuResources()
    private val visibility = DepthStream(geometry)
    private var depth: GpuTextureView? = null
    private var image: GpuTextureView? = null
    private var emission: GpuTextureView? = null
    private var glow: RadiancePyramid? = null
    private var field: GpuTextureView? = null
    private var history: Array<GpuTextureView>? = null
    private var writeIndex = 0
    private val clear = Vector4f()
    private var glowing = false
    val glowMap get() = if (glowing) glow?.view else null
    val view get() = requireNotNull(image)
    val valid get() = image != null

    fun lighting() = field ?: resources.allocate {
        attachment("World illumination", GpuFormat.RGBA16_FLOAT, view.getWidth(0), view.getHeight(0), resources)
    }.also { field = it }

    fun nextLighting(): GpuTextureView {
        val pair = history ?: resources.allocate {
            Array(2) { attachment("Surface history $it", GpuFormat.RGBA32_FLOAT, view.getWidth(0), view.getHeight(0), resources) }
        }.also { history = it }
        writeIndex = writeIndex xor 1
        return pair[writeIndex]
    }

    val previousLighting get() = checkNotNull(history)[writeIndex xor 1]

    fun capture(encoder: CommandEncoder, target: SceneTarget, plan: SkyPlan) {
        val color = target.color
        val sceneDepth = target.depth
        val width = plan.width
        val height = plan.height
        val emitters = plan.glow
        if (image?.getWidth(0) != width || image?.getHeight(0) != height) {
            close()
            val nextDepth: GpuTextureView
            image = resources.allocate {
                nextDepth = attachment("Model mask", GpuFormat.D32_FLOAT, width, height, resources)
                attachment("Scene radiance and depth", GpuFormat.RGBA16_FLOAT, width, height, resources)
            }
            depth = nextDepth
        }
        if (emitters && glow == null) {
            val nextEmission: GpuTextureView
            glow = resources.allocate {
                nextEmission = attachment("Emitting surfaces", GpuFormat.RGBA16_FLOAT, width, height, resources)
                RadiancePyramid("Filtered emission", width, height, resources)
            }
            emission = nextEmission
        }
        glowing = emitters
        val surface = requireNotNull(depth)
        val glowTexture = if (emitters) emission else null
        if (visibility.prepare(emission = emitters)) {
            val layout = if (emitters) emissionLayout else DepthPass.layout
            val descriptor = RenderPassDescriptor.builder({ "Model visibility" }, layout).apply {
                if (glowTexture != null) withAttachment(glowTexture, clear)
                withAttachment(surface, 1f)
            }.build()
            encoder.createRenderPass(descriptor).use { visibility.draw(it) }
        }
        val cache = RenderSystem.getSamplerCache()
        val bloom = if (emitters) glow else null
        val pass = if (bloom == null) encoder.createRenderPass({ "World reflection capture" }, hdr, view, Optional.empty())
        else encoder.createRenderPass({ "World light capture" }, paired, view, bloom.target)
        pass.use {
            val pipeline = (if (emitters) luminous else capture).getValue(target.encoding)
            pass.setPipeline(RenderSystem.getCompiledPipeline(pipeline, pass.activeSubpass()))
            pass.setUniform("SceneColor", color, cache.getClampToEdge(FilterMode.LINEAR))
            pass.setUniform("SceneDepth", sceneDepth, cache.getClampToEdge(FilterMode.NEAREST))
            pass.setUniform("ModelDepth", surface, cache.getClampToEdge(FilterMode.NEAREST))
            if (glowTexture != null) pass.setUniform("Emission", glowTexture, cache.getClampToEdge(FilterMode.NEAREST))
            pass.pushConstants(plan.captureConstants)
            pass.draw(3, 1, 0, 0)
        }
        bloom?.filter(encoder)
    }

    fun bind(pass: RenderPass, filter: FilterMode = FilterMode.NEAREST) {
        pass.setUniform("WorldFrame", view, RenderSystem.getSamplerCache().getClampToEdge(filter))
    }

    override fun close() {
        depth = null
        image = null
        emission = null
        glowing = false
        glow = null
        field = null
        history = null
        visibility.use { resources.close() }
    }

    companion object {
        val hdr: RenderPassLayout = RenderPassLayout.simple("World radiance", GpuFormat.RGBA16_FLOAT, 1)
        private val paired = RenderPassLayout.simple("World light capture", GpuFormat.RGBA16_FLOAT, 2)
        val emissionLayout: RenderPassLayout =
            RenderPassLayout.simple("Emitting surfaces", GpuFormat.RGBA16_FLOAT, 1, GpuFormat.D32_FLOAT)
        private val capture = SceneEncoding.entries.associateWith { pipeline(false, it) }
        private val luminous = SceneEncoding.entries.associateWith { pipeline(true, it) }

        private fun pipeline(emission: Boolean, encoding: SceneEncoding) = RenderPipeline.builder().apply {
            withLocation(ShaderAssets.id("world/capture/$emission/${encoding.name.lowercase()}"))
            encoding.configure(this)
            withVertexShader(ShaderAssets.id("core/fullscreen"))
            withFragmentShader(ShaderAssets.id("core/world_frame"))
            withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
            withCull(false)
            if (emission) {
                withShaderDefine("CAPTURE_EMISSION")
                withColorTargetStates(0, 1) { ColorTargetState.DEFAULT }
            } else withColorTargetState(ColorTargetState.DEFAULT)
            withPushConstantSize(80)
            withBindGroupLayout(BindGroupLayout.builder().apply {
                withUniform("SceneColor", UniformType.COMBINED_IMAGE_SAMPLER)
                withUniform("SceneDepth", UniformType.COMBINED_IMAGE_SAMPLER)
                withUniform("ModelDepth", UniformType.COMBINED_IMAGE_SAMPLER)
                if (emission) withUniform("Emission", UniformType.COMBINED_IMAGE_SAMPLER)
            }.build())
        }.build()

        fun attachment(name: String, format: GpuFormat, width: Int, height: Int, resources: GpuResources): GpuTextureView {
            val device = RenderSystem.getDevice()
            val usage = GpuTexture.USAGE_RENDER_ATTACHMENT or GpuTexture.USAGE_TEXTURE_BINDING
            val texture = resources.track(device.createTexture(name, usage, format, width, height, 1, 1))
            return resources.track(device.createTextureView(texture))
        }
    }
}
