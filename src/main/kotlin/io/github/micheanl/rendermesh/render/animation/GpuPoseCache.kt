package io.github.micheanl.rendermesh.render.animation

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.GpuFormat
import com.mojang.renderpearl.api.commands.CommandEncoder
import com.mojang.renderpearl.api.commands.RenderPass
import com.mojang.renderpearl.api.device.DeviceLimits
import com.mojang.renderpearl.api.pipeline.RenderPassLayout
import com.mojang.renderpearl.api.textures.FilterMode
import com.mojang.renderpearl.api.textures.GpuTexture
import io.github.micheanl.rendermesh.render.geometry.GpuMesh
import io.github.micheanl.rendermesh.render.pipeline.ModelPipelines
import io.github.micheanl.rendermesh.render.pipeline.PipelineKey
import org.lwjgl.system.MemoryStack

internal class GpuPoseCache(private val mesh: GpuMesh, private val vertices: Int) {
    private val skin = mesh.skin
    private val morphs = mesh.morphs
    private val skinned by lazy(LazyThreadSafetyMode.NONE) {
        ModelPipelines[PipelineKey.forPose(skin, mesh.compact, mesh.tangents != null)]
    }
    private val morphed by lazy(LazyThreadSafetyMode.NONE) {
        ModelPipelines[PipelineKey.forPose(null, mesh.compact, mesh.tangents != null && morphs?.hasDirections == true)]
    }
    private val positions = target("Skinned positions")
    private val normals by lazy(LazyThreadSafetyMode.NONE) { target("Skinned normals") }
    private val tangents by lazy(LazyThreadSafetyMode.NONE) { target("Skinned tangents") }
    var positionsOnly = false
        private set
    private var poseRevision = -1L
    private var morphRevision = -1L

    private fun target(label: String) = mesh.resources.allocate {
        val device = RenderSystem.getDevice()
        val usage = GpuTexture.USAGE_RENDER_ATTACHMENT or GpuTexture.USAGE_TEXTURE_BINDING
        val texture = mesh.resources.track(device.createTexture(label, usage, FORMAT, WIDTH, Math.ceilDiv(vertices, WIDTH), 1, 1))
        mesh.resources.track(device.createTextureView(texture))
    }

    fun prepare() {
        val pose = skin?.pose?.revision ?: 0L
        val weights = morphs?.weights?.revision ?: 0L
        if (pose == poseRevision && weights == morphRevision) return
        render(RenderSystem.getDevice().createCommandEncoder())
        poseRevision = pose
        morphRevision = weights
    }

    private fun render(encoder: CommandEncoder) {
        val active = morphs?.takeIf { it.weights.activeCount != 0 }
        val joints = skin?.takeIf { it.active }
        val pipelines = if (joints == null) morphed else skinned
        val pipeline = pipelines.withMorphs(active, appearance = false).skinPass
        val single = joints == null && active?.hasDirections != true
        val render = when {
            single -> encoder.createRenderPass({ "Model morphs" }, positionLayout, positions)
            pipelines.tangents -> encoder.createRenderPass({ "Model skinning" }, tangentLayout, positions, normals, tangents)
            else -> encoder.createRenderPass({ "Model skinning" }, layout, positions, normals)
        }
        render.use { pass ->
            pass.setPipeline(RenderSystem.getCompiledPipeline(pipeline, pass.activeSubpass()))
            MemoryStack.stackPush().use { pass.pushConstants(it.malloc(Int.SIZE_BYTES).putInt(0, vertices)) }
            pass.setUniform("PackedVertices", mesh.vertices.buffer())
            if (pipelines.tangents) pass.setUniform("Tangents", requireNotNull(mesh.tangents))
            joints?.bind(pass)
            active?.bind(pass, appearance = false)
            pass.draw(3, 1, 0, 0)
        }
        positionsOnly = single
    }

    fun bind(pass: RenderPass, shaded: Boolean, tangent: Boolean) {
        val sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST)
        pass.setUniform("SkinnedPositions", positions, sampler)
        if (!shaded || positionsOnly) return
        pass.setUniform("SkinnedNormals", normals, sampler)
        if (tangent) pass.setUniform("SkinnedTangents", tangents, sampler)
    }

    companion object {
        const val WIDTH = 256
        private val FORMAT = GpuFormat.RGBA32_FLOAT
        private val positionLayout = RenderPassLayout.simple("Model morphs", FORMAT, 1)
        private val layout = RenderPassLayout.simple("Model skinning", FORMAT, 2)
        private val tangentLayout = RenderPassLayout.simple("Model tangent skinning", FORMAT, 3)

        fun shouldShare(vertices: Int, instances: Int, skin: GpuSkin?, morphs: GpuMorphs?, tangents: Boolean): Boolean {
            if (morphs?.shouldShare(instances) == true) return true
            if (skin?.active != true) return false
            if (skin.shouldShare(instances)) return true
            if (tangents) return false
            val complex = skin.extended && (morphs?.weights?.activeCount ?: 0) > 0
            val minimum = if (complex) 32 else 64
            val work = if (complex) 163840L else 327680L
            return instances >= minimum && vertices.toLong() * instances >= work
        }

        fun supports(vertices: Int, limits: DeviceLimits): Boolean {
            val size = limits.maxTextureSizeForFormat(FORMAT)
            return WIDTH <= size && Math.ceilDiv(vertices, WIDTH) <= size
        }
    }
}
