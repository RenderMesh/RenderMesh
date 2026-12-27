package io.github.micheanl.rendermesh.render.animation

import com.mojang.blaze3d.pipeline.RenderPipeline
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.GpuFormat
import com.mojang.renderpearl.api.buffers.GpuBuffer
import com.mojang.renderpearl.api.commands.RenderPass
import com.mojang.renderpearl.api.pipeline.BindGroupLayout
import com.mojang.renderpearl.api.pipeline.ColorTargetState
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology
import com.mojang.renderpearl.api.pipeline.RenderPassLayout
import com.mojang.renderpearl.api.pipeline.UniformType
import com.mojang.renderpearl.api.textures.GpuTexture
import io.github.micheanl.rendermesh.ffm.EntityVertices
import io.github.micheanl.rendermesh.render.geometry.GpuMesh
import io.github.micheanl.rendermesh.render.pipeline.ModelLayouts
import io.github.micheanl.rendermesh.render.pipeline.ShaderAssets
import io.github.micheanl.rendermesh.render.resource.GpuResources
import java.lang.foreign.Arena
import org.lwjgl.system.MemoryStack

internal class EntityPose(private val mesh: GpuMesh, private val template: Template) {
    class Template(resources: GpuResources, data: EntityVertices.Packed, val rebuildTangents: Boolean) {
        val count = data.vertices.remaining() / EntityVertices.STRIDE
        private val device = RenderSystem.getDevice()
        val vertices = resources.track(device.createBuffer({ "Entity rest pose" },
            GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER, data.vertices))
        val mapping = resources.track(device.createBuffer({ "Entity vertex mapping" },
            GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER, checkNotNull(data.mapping)))
    }

    private val count = template.count
    private val rebuildTangents = template.rebuildTangents
    private val height = Math.ceilDiv(count, GpuPoseCache.WIDTH)
    val bytes = height.toLong() * GpuPoseCache.WIDTH * EntityVertices.STRIDE
    private val device = RenderSystem.getDevice()
    private val target by lazy(LazyThreadSafetyMode.NONE) {
        mesh.resources.track(device.createTexture("Animated entity vertices",
            GpuTexture.USAGE_RENDER_ATTACHMENT or GpuTexture.USAGE_COPY_SRC, FORMAT, WIDTH, height, 1, 1))
    }
    private val view by lazy(LazyThreadSafetyMode.NONE) { mesh.resources.track(device.createTextureView(target)) }

    fun write(output: GpuBuffer, pose: GpuPoseCache?, light: Int, tint: Int, rows: IntArray?) {
        mesh.dynamic?.prepare()
        val encoder = device.createCommandEncoder()
        encoder.createRenderPass({ "Animate entity" }, layout, view).use { pass ->
            if (rows == null) draw(pass, mesh, pose, light, tint, 0, 0)
            else for (i in rows.indices step 2) {
                pass.enableScissor(0, rows[i], WIDTH, rows[i + 1] - rows[i])
                draw(pass, mesh, pose, light, tint, 0, 0)
            }
        }
        if (rows == null) encoder.copyTextureToBuffer(target, output, 0L, 0)
        else for (i in rows.indices step 2) {
            val offset = rows[i].toLong() * GpuPoseCache.WIDTH * EntityVertices.STRIDE
            encoder.copyTextureToBuffer(target, output, offset, 0, 0, rows[i], WIDTH, rows[i + 1] - rows[i])
        }
    }

    fun draw(pass: RenderPass, source: GpuMesh, pose: GpuPoseCache?, light: Int, tint: Int, layers: Int, first: Int) {
        val dynamic = source.dynamic
        val channels = when {
            pose == null -> 0
            pose.positionsOnly || !source.hasNormals -> 1
            source.tangents == null -> 2
            else -> 3
        }
        val attributes = source.morphs?.takeIf { it.hasAttributes && it.weights.activeCount != 0 }
        val variant = when {
            attributes == null -> 0
            attributes.activeOnly -> 2
            else -> 1
        }
        val key = 32 * variant + channels + (if (dynamic == null) 0 else 4) + (if (source.hasNormals) 0 else 8) +
            (if (rebuildTangents) 16 else 0)
        val variants = when (layers) {
            0 -> pipelines
            2 -> geometryPipelines
            else -> attributePipelines
        }
        val pipeline = variants[key] ?: pipeline(channels, dynamic != null, !source.hasNormals, rebuildTangents, variant, layers)
            .also { variants[key] = it }
        pass.setPipeline(RenderSystem.getCompiledPipeline(pipeline, pass.activeSubpass()))
        pass.setUniform("EntityTemplate", template.vertices)
        pass.setUniform("EntityMapping", template.mapping)
        pose?.bind(pass, channels >= 2, channels == 3)
        dynamic?.bind(pass)
        attributes?.bind(pass, shaded = false)
        MemoryStack.stackPush().use {
            val data = it.malloc(PARAMETERS + if (layers == 0) 0 else Int.SIZE_BYTES)
                .putInt(count).putInt(tint).putInt(light)
            if (layers != 0) data.putInt(first)
            pass.pushConstants(data.flip())
        }
        pass.draw(3, 1, 0, 0)
    }

    companion object {
        private const val PARAMETERS = 3 * Int.SIZE_BYTES
        private const val PAIRS = EntityVertices.STRIDE / 8
        private const val WIDTH = GpuPoseCache.WIDTH * PAIRS
        private val FORMAT = GpuFormat.RG32_UINT
        private val layout = RenderPassLayout.simple("Animated entity", FORMAT, 1)
        private val bindings = BindGroupLayout.builder()
            .withUniform("EntityTemplate", UniformType.TEXEL_BUFFER, FORMAT)
            .withUniform("EntityMapping", UniformType.TEXEL_BUFFER, GpuFormat.R32_UINT)
            .build()
        private val pipelines = arrayOfNulls<RenderPipeline>(96)
        private val geometryPipelines = arrayOfNulls<RenderPipeline>(96)
        private val attributePipelines = arrayOfNulls<RenderPipeline>(96)

        fun create(resources: GpuResources, geometry: EntityVertices, overlay: Int, fullBright: Int): Template? {
            val count = geometry.count
            val limits = RenderSystem.getDevice().deviceInfo.limits()
            val size = limits.maxTextureSizeForFormat(FORMAT)
            if (WIDTH > size || Math.ceilDiv(count, GpuPoseCache.WIDTH) > size ||
                count > limits.maxTexelBufferElements() / PAIRS || geometry.mappingSize > limits.maxTexelBufferElements() ||
                geometry.mappingSize > Int.MAX_VALUE / Int.SIZE_BYTES) return null
            return Arena.ofConfined().use { arena ->
                val data = geometry.pack(arena, 0, -1, overlay, fullBright, true)
                resources.allocate { Template(resources, data, geometry.rebuildTangents) }
            }
        }

        private fun pipeline(
            channels: Int, dynamic: Boolean, flat: Boolean, rebuild: Boolean, variant: Int, layers: Int,
        ) = RenderPipeline.builder().apply {
            val mode = if (dynamic) "dynamic" else "mesh"
            val basis = when {
                flat -> "face"
                rebuild -> "tangent"
                else -> "vertex"
            }
            val attributes = if (variant == 0) "" else "attributes/$variant/"
            withLocation(ShaderAssets.id("entity/pose/$layers/$mode/$basis/$attributes$channels"))
            withVertexShader(ShaderAssets.id("core/fullscreen"))
            withFragmentShader(ShaderAssets.id("core/entity_pose"))
            withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
            withCull(false)
            withColorTargetState(ColorTargetState.DEFAULT)
            withPushConstantSize(PARAMETERS + if (layers == 0) 0 else Int.SIZE_BYTES)
            withBindGroupLayout(bindings)
            withShaderDefine("ROW_WIDTH", if (layers == 0) WIDTH else GpuPoseCache.WIDTH)
            if (layers != 0) withShaderDefine("ATLAS", layers)
            withShaderDefine("ENTITY_PAIRS", PAIRS)
            if (variant != 0) {
                withBindGroupLayout(ModelLayouts.morphs)
                withBindGroupLayout(ModelLayouts.morphAttributes)
                withShaderDefine("MORPHS")
                withShaderDefine("MORPH_ATTRIBUTES")
                if (variant == 2) withShaderDefine("ACTIVE_MORPHS")
            }
            if (flat) withShaderDefine("FACE_NORMALS")
            if (rebuild) withShaderDefine("REBUILD_TANGENTS")
            if (dynamic) {
                withShaderDefine("DYNAMIC_SURFACE")
                withBindGroupLayout(ModelLayouts.dynamicSurface)
            }
            if (channels >= 1) {
                withShaderDefine("POSE_WIDTH", GpuPoseCache.WIDTH)
                withBindGroupLayout(ModelLayouts.posedPositions)
            }
            if (channels >= 2) withBindGroupLayout(ModelLayouts.posedNormals)
            else withShaderDefine("POSE_POSITIONS_ONLY")
            if (channels == 3) {
                withShaderDefine("TANGENTS")
                withBindGroupLayout(ModelLayouts.posedTangents)
            }
        }.build()
    }
}
