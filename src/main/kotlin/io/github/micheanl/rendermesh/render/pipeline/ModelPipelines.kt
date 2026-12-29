package io.github.micheanl.rendermesh.render.pipeline

import com.mojang.blaze3d.pipeline.RenderPipeline
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.renderpearl.api.GpuFormat
import com.mojang.renderpearl.api.pipeline.BindGroupLayout
import com.mojang.renderpearl.api.pipeline.BlendFactor
import com.mojang.renderpearl.api.pipeline.BlendFunction
import com.mojang.renderpearl.api.pipeline.BlendOp
import com.mojang.renderpearl.api.pipeline.ColorTargetState
import com.mojang.renderpearl.api.pipeline.CompareOp
import com.mojang.renderpearl.api.pipeline.DepthStencilState
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology
import io.github.micheanl.rendermesh.geometry.Topology
import com.mojang.renderpearl.api.pipeline.UniformType
import io.github.micheanl.rendermesh.render.animation.GpuMorphs
import io.github.micheanl.rendermesh.render.animation.GpuPoseCache
import io.github.micheanl.rendermesh.render.animation.SkinWeightLayout
import io.github.micheanl.rendermesh.render.backend.vulkan.MeshShaderCompiler
import io.github.micheanl.rendermesh.render.draw.DepthMode
import io.github.micheanl.rendermesh.render.geometry.CompactVertexFormat
import io.github.micheanl.rendermesh.render.geometry.meshlet.IndexedMeshlets
import io.github.micheanl.rendermesh.render.geometry.meshlet.SequentialMeshlets
import io.github.micheanl.rendermesh.render.material.GpuSurface
import io.github.micheanl.rendermesh.render.material.Optics
import net.minecraft.client.renderer.BindGroupLayouts
import net.minecraft.client.renderer.oit.OitStage
import net.minecraft.client.renderer.pipeline.RenderPipelines

internal class ModelPipelines private constructor(private val key: PipelineKey) {
    companion object {
        private val cache = mutableMapOf<PipelineKey, ModelPipelines>()
        private val shader = ShaderAssets.id("core/model")
        private val meshShader = ShaderAssets.id("core/meshlet")

        operator fun get(key: PipelineKey) = cache.getOrPut(key) { ModelPipelines(key) }
    }

    private val surface by lazy(LazyThreadSafetyMode.NONE) { GpuSurface.layout(key.slots) }

    private val geometry by lazy(LazyThreadSafetyMode.NONE) {
        val vertices = if (key.compact) GpuFormat.RGBA32_UINT else GpuFormat.R32_UINT
        val groups = if (key.sequential) GpuFormat.RGBA32_UINT else GpuFormat.R32_UINT
        BindGroupLayout.builder()
            .withUniform("PackedVertices", UniformType.TEXEL_BUFFER, vertices)
            .withUniform("Meshlets", UniformType.TEXEL_BUFFER, groups)
            .withUniform("InstanceRows", UniformType.TEXEL_BUFFER, GpuFormat.RGBA32_FLOAT)
            .build()
    }

    val layered by lazy(LazyThreadSafetyMode.NONE) { ModelPipelines[key.copy(layered = true)] }
    private var encoded: ModelPipelines? = null

    fun output(target: SceneTarget?): ModelPipelines {
        if (target == null || target.encoding == SceneEncoding.SRGB) return this
        return encoded?.takeIf { it.key.encoding == target.encoding && it.key.attachments == target.attachments }
            ?: ModelPipelines[key.copy(encoding = target.encoding, attachments = target.attachments)].also { encoded = it }
    }

    val withoutFog by lazy(LazyThreadSafetyMode.NONE) { ModelPipelines[key.copy(fog = false)] }
    private val refraction by lazy(LazyThreadSafetyMode.NONE) {
        Refraction.entries.associateWith { ModelPipelines[key.copy(background = it)] }
    }
    fun withBackground(layer: Refraction) = refraction.getValue(layer)
    val withEnvironment by lazy(LazyThreadSafetyMode.NONE) {
        if (key.shading == Shading.PBR) ModelPipelines[key.copy(environment = true)] else this
    }
    val sheen get() = key.sheen
    val environment get() = key.environment
    val withReflections by lazy(LazyThreadSafetyMode.NONE) {
        if (key.environment) ModelPipelines[key.copy(reflections = true)] else this
    }
    val withWorldBlocks by lazy(LazyThreadSafetyMode.NONE) {
        if (key.environment) ModelPipelines[key.copy(worldBlocks = true)] else this
    }
    val withSceneLights by lazy(LazyThreadSafetyMode.NONE) {
        val shading = if (key.shading == Shading.VERTEX) Shading.FRAGMENT else key.shading
        ModelPipelines[key.copy(shading = shading, sceneLights = true, faceLighting = false)]
    }
    val sceneLights get() = key.sceneLights
    val lights get() = key.lights
    val tangents get() = key.tangents
    val secondary get() = key.secondary
    private val attributes by lazy(LazyThreadSafetyMode.NONE) { ModelPipelines[key.copy(morphAttributes = true)] }
    private val morphed by lazy(LazyThreadSafetyMode.NONE) { ModelPipelines[key.copy(morphing = Morphing.ALL)] }
    private val activeMorphs by lazy(LazyThreadSafetyMode.NONE) { ModelPipelines[key.copy(morphing = Morphing.ACTIVE)] }
    private val orientedMorphs by lazy(LazyThreadSafetyMode.NONE) { ModelPipelines[key.copy(morphing = Morphing.ORIENTED)] }
    private val activeOriented by lazy(LazyThreadSafetyMode.NONE) {
        ModelPipelines[key.copy(morphing = Morphing.ACTIVE_ORIENTED)]
    }
    val posed by lazy(LazyThreadSafetyMode.NONE) { ModelPipelines[key.copy(pose = PoseLayout.ORIENTED)] }
    val displaced by lazy(LazyThreadSafetyMode.NONE) { ModelPipelines[key.copy(pose = PoseLayout.POSITIONS)] }
    val solid by lazy(LazyThreadSafetyMode.NONE) { create("solid") }
    val meshSolid by lazy(LazyThreadSafetyMode.NONE) { create("solid", mesh = true) }
    val translucent by lazy(LazyThreadSafetyMode.NONE) { create("translucent", blend = true) }
    val glass by lazy(LazyThreadSafetyMode.NONE) { create("glass", blend = true, blendCoverage = false) }
    val oit by lazy(LazyThreadSafetyMode.NONE) { stages(false) }
    val meshOit by lazy(LazyThreadSafetyMode.NONE) { stages(true) }
    val masked get() = key.masked
    val coverage by lazy(LazyThreadSafetyMode.NONE) { ModelPipelines[key.copy(masked = true)] }

    private val depthVariant by lazy(LazyThreadSafetyMode.NONE) {
        val stripped = PipelineKey(Shading.FRAGMENT, key.weights, extended = key.extended,
            additionalWeights = key.additionalWeights, spherical = key.spherical,
            morphAttributes = key.morphAttributes, morphing = key.morphing?.let { if (it.active) Morphing.ACTIVE else Morphing.ALL },
            pose = key.pose?.let { PoseLayout.POSITIONS }, dynamic = key.dynamic, compact = key.compact,
            textured = key.textured, masked = key.masked, topology = key.topology)
        ModelPipelines[stripped]
    }

    private val culledDepthVariant by lazy(LazyThreadSafetyMode.NONE) {
        ModelPipelines[depthVariant.key.copy(cull = true)]
    }

    fun depth(
        mode: DepthMode, instanced: Boolean, blended: Boolean, emitter: Boolean, secondary: Boolean,
        peel: Boolean, extended: Boolean,
    ): RenderPipeline {
        val variant = when {
            mode == DepthMode.FILTER -> this
            mode.cull(key.cull) -> culledDepthVariant
            else -> depthVariant
        }
        val shaders = if (instanced) variant.instances else variant.single
        return when {
            mode == DepthMode.FILTER -> if (blended) shaders.blendedFilter else shaders.filter
            instanced && extended -> shaders.extended
            peel -> shaders.peel
            mode != DepthMode.EMISSION -> shaders.depth
            !emitter -> shaders.occluder
            secondary -> shaders.secondaryEmitter
            else -> shaders.emitter
        }
    }

    fun withMorphs(morphs: GpuMorphs?, appearance: Boolean = true): ModelPipelines {
        if (morphs == null) return this
        val pipeline = when {
            morphs.hasDirections -> if (morphs.activeOnly) activeOriented else orientedMorphs
            morphs.activeOnly -> activeMorphs
            else -> morphed
        }
        return if (appearance && morphs.hasAttributes) pipeline.attributes else pipeline
    }

    private fun stages(mesh: Boolean) = OitStage.entries.associateWith { stage ->
        create(stage.name.lowercase(), when (stage) {
            OitStage.DEPTH_BOUNDS -> RenderPipelines.OIT_DEPTH_BOUNDS_SNIPPET
            OitStage.TRANSMITTANCE -> RenderPipelines.OIT_TRANSMITTANCE_SNIPPET
            OitStage.ACCUMULATE -> RenderPipelines.OIT_ACCUMULATE_SNIPPET
        }, mesh = mesh)
    }

    private fun StringBuilder.appendAnimation() {
        if (key.topology != Topology.TRIANGLES) append(key.topology.name.lowercase()).append('/')
        key.weights?.let { append("skin/").append(it.format.blockSize()).append('/') }
        if (key.dynamic) append("dynamic/")
        if (key.extended) append("deform/")
        if (key.additionalWeights) append("weights/")
        if (key.spherical) append("spherical/")
        if (key.morphing != null) append("morphs/")
        if (key.morphing?.active == true) append("active/")
        if (key.morphing?.directions == true) append("directions/")
        if (key.morphAttributes) append("attributes/")
    }

    private fun RenderPipeline.Builder.animate(shaded: Boolean = true) {
        if (key.dynamic) {
            withBindGroupLayout(ModelLayouts.dynamicSurface)
            withShaderDefine("DYNAMIC_SURFACE")
        }
        key.weights?.let { weights ->
            withBindGroupLayout(ModelLayouts.skeleton.getValue(weights))
            withShaderDefine("SKINNED", weights.influences)
            if (weights == SkinWeightLayout.PACKED_PAIR) withShaderDefine("PACKED_PAIR")
            if (key.extended) withShaderDefine("ADVANCED_SKINNING")
            if (key.additionalWeights) {
                withBindGroupLayout(ModelLayouts.additionalWeights)
                withShaderDefine("ADDITIONAL_WEIGHTS")
            }
            if (key.spherical) {
                withBindGroupLayout(ModelLayouts.deformations)
                withShaderDefine("SPHERICAL_SKINNING")
            }
        }
        if (key.morphing != null) {
            withBindGroupLayout(ModelLayouts.morphs)
            withShaderDefine("MORPHS")
            if (key.morphing.active) withShaderDefine("ACTIVE_MORPHS")
            if (key.morphAttributes) {
                withBindGroupLayout(ModelLayouts.morphAttributes)
                withShaderDefine("MORPH_ATTRIBUTES")
            }
            if (key.morphing.directions && shaded) {
                withBindGroupLayout(ModelLayouts.morphDirections)
                withShaderDefine("MORPH_DIRECTIONS")
            }
        }
    }

    private val single by lazy(LazyThreadSafetyMode.NONE) { DepthPipelines(false) }
    private val instances by lazy(LazyThreadSafetyMode.NONE) { DepthPipelines(true) }

    private inner class DepthPipelines(instanced: Boolean) {
        val filter by lazy(LazyThreadSafetyMode.NONE) { depthPipeline(instanced, false, false, key.secondary, filter = true) }
        val blendedFilter by lazy(LazyThreadSafetyMode.NONE) {
            depthPipeline(instanced, false, false, key.secondary, filter = true, blend = true)
        }
        val extended by lazy(LazyThreadSafetyMode.NONE) { depthPipeline(instanced, false, false, false, extended = true) }
        val peel by lazy(LazyThreadSafetyMode.NONE) { depthPipeline(instanced, false, false, false, peel = true) }
        val depth by lazy(LazyThreadSafetyMode.NONE) { depthPipeline(instanced, false, false, false) }
        val occluder by lazy(LazyThreadSafetyMode.NONE) { depthPipeline(instanced, true, false, false) }
        val emitter by lazy(LazyThreadSafetyMode.NONE) { depthPipeline(instanced, true, true, false) }
        val secondaryEmitter by lazy(LazyThreadSafetyMode.NONE) { depthPipeline(instanced, true, true, true) }
    }

    private fun RenderPipeline.Builder.primitives() {
        withPrimitiveTopology(when (key.topology) {
            Topology.POINTS -> PrimitiveTopology.POINTS
            Topology.LINES -> PrimitiveTopology.DEBUG_LINES
            Topology.TRIANGLES -> PrimitiveTopology.TRIANGLES
        })
        if (key.topology != Topology.TRIANGLES) withShaderDefine("LINEAR_PRIMITIVE")
        if (key.topology == Topology.POINTS) withShaderDefine("POINT_PRIMITIVE")
    }

    private fun StringBuilder.appendOptics() {
        if (key.specularGlossiness) append("specular_glossiness/")
        if (key.clearcoat) append("coat/")
        if (key.anisotropy) append("anisotropic/")
        if (key.sheen) append("sheen/")
        if (key.iridescence) append("iridescence/")
        if (key.retroreflection) append("retroreflection/")
        if (key.scatter) append("scatter/")
        if (key.diffuseTransmission) append("diffuse_transmission/")
        if (key.optics != Optics.NONE) append("optics/").append(key.optics.name.lowercase()).append('/')
    }

    private fun RenderPipeline.Builder.opticalInputs() {
        if (key.specularGlossiness) withShaderDefine("SPECULAR_GLOSSINESS")
        if (key.clearcoat) withShaderDefine("CLEARCOAT")
        if (key.anisotropy) withShaderDefine("ANISOTROPY")
        if (key.sheen) withShaderDefine("SHEEN")
        if (key.iridescence) withShaderDefine("IRIDESCENCE")
        if (key.retroreflection) withShaderDefine("RETROREFLECTION")
        if (key.scatter) withShaderDefine("SCATTER")
        if (key.diffuseTransmission) withShaderDefine("DIFFUSE_TRANSMISSION")
        key.optics.define(this)
        key.packing?.let { withShaderDefine(it.name) }
    }

    private fun depthPipeline(
        instanced: Boolean, capture: Boolean, emitter: Boolean, secondary: Boolean,
        filter: Boolean = false, blend: Boolean = false, peel: Boolean = false, extended: Boolean = filter,
    ): RenderPipeline {
        val coordinates = key.masked || emitter || filter
        val path = buildString {
            append("model/depth/")
            if (key.cull) append("cull/")
            if (instanced) append(if (extended) "instanced_optics/" else "instanced/")
            if (capture) append("capture/")
            if (peel) append("peel/")
            if (filter) {
                append(if (blend) "blended_filter/" else "filter/")
                appendOptics()
                key.packing?.let { append(it.name.lowercase()).append('/') }
                for (slot in key.slots) append(slot.name.lowercase()).append("_map/")
            }
            if (emitter) append("emitter/")
            if (secondary) append("secondary/")
            appendAnimation()
            if (key.pose != null) append("posed/")
            if (key.compact) append("compact/")
            if (key.textured) append("texture/")
            append(if (key.masked) "mask" else "solid")
        }
        return RenderPipeline.builder().apply {
            withLocation(ShaderAssets.id(path))
            withVertexShader(ShaderAssets.id("core/shadow"))
            withFragmentShader(ShaderAssets.id("core/shadow"))
            primitives()
            withVertexBinding(0, if (key.compact) CompactVertexFormat.format else DefaultVertexFormat.POSITION_TEX_COLOR_NORMAL)
            withCull(key.cull)
            withDepthStencilState(DepthStencilState(CompareOp.LESS_THAN, !filter))
            val constants = (if (instanced) 0 else 64) + (if (coordinates) 32 else 0) +
                (if (!filter) 0 else if (instanced) 16 else 32)
            if (constants > 0) withPushConstantSize(constants)
            if (instanced) {
                withVertexBinding(1, if (extended) ModelLayouts.filteredClips else ModelLayouts.clips)
                withShaderDefine("INSTANCED")
            }
            if (key.compact) withShaderDefine("POSITION_NORMAL")
            if (key.masked) withShaderDefine("MASKED")
            if (peel) {
                withShaderDefine("PEEL_DEPTH")
                withBindGroupLayout(ModelLayouts.layerDepth)
            }
            if (capture) {
                withShaderDefine("CAPTURE_EMISSION")
                withColorTargetState(ColorTargetState.DEFAULT)
            }
            if (emitter) {
                withShaderDefine("EMITTER")
                withBindGroupLayout(ModelLayouts.emitter)
            }
            if (secondary) {
                withShaderDefine("SECONDARY_UV")
                withBindGroupLayout(ModelLayouts.secondary)
            }
            if (filter) {
                withShaderDefine("FILTER_SHADOW")
                if (blend) withShaderDefine("BLENDED_SHADOW")
                opticalInputs()
                withBindGroupLayout(surface)
                if (key.slots.isNotEmpty()) withShaderDefine("SURFACE_MAPS", key.slots.size)
                for ([index, slot] in key.slots.withIndex()) withShaderDefine(slot.name + "_MAP", index)
                withColorTargetState(ColorTargetState(BlendFunction(
                    BlendFactor.DST_COLOR, BlendFactor.ZERO, BlendOp.ADD,
                    BlendFactor.ONE, BlendFactor.ONE, BlendOp.MAX,
                )))
            }
            if (coordinates && key.textured) {
                withShaderDefine("TEXTURED")
                withBindGroupLayout(BindGroupLayouts.SAMPLER0)
            }
            if (key.pose != null) {
                withShaderDefine("POSE_WIDTH", GpuPoseCache.WIDTH)
                withBindGroupLayout(ModelLayouts.posedPositions)
            }
            animate(false)
        }.build()
    }

    val skinPass by lazy(LazyThreadSafetyMode.NONE) {
        val positionsOnly = key.weights == null && key.morphing?.directions != true
        val path = buildString {
            append("model/pose/")
            if (key.compact) append("compact/")
            if (key.tangents) append("tangent/")
            appendAnimation()
            append("vertices")
        }
        val format = if (key.compact) GpuFormat.RGBA32_UINT else GpuFormat.R32_UINT
        val vertices = BindGroupLayout.builder().withUniform("PackedVertices", UniformType.TEXEL_BUFFER, format).build()
        RenderPipeline.builder().apply {
            withLocation(ShaderAssets.id(path))
            withVertexShader(ShaderAssets.id("core/fullscreen"))
            withFragmentShader(ShaderAssets.id("core/skin"))
            withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
            withCull(false)
            if (positionsOnly) {
                withColorTargetState(ColorTargetState.DEFAULT)
                withShaderDefine("POSE_POSITIONS_ONLY")
            } else withColorTargetStates(0, if (key.tangents) 2 else 1) { ColorTargetState.DEFAULT }
            withBindGroupLayout(vertices)
            withPushConstantSize(Int.SIZE_BYTES)
            withShaderDefine("POSE_WIDTH", GpuPoseCache.WIDTH)
            if (key.compact) withShaderDefine("POSITION_NORMAL")
            if (key.tangents) {
                withBindGroupLayout(ModelLayouts.tangents)
                withShaderDefine("TANGENTS")
            }
            animate()
        }.build()
    }

    private fun create(
        name: String, snippet: RenderPipeline.Snippet? = null, blend: Boolean = false, mesh: Boolean = false,
        blendCoverage: Boolean = blend,
    ) =
        RenderPipeline.builder().apply {
            val shaded = snippet == null || snippet === RenderPipelines.OIT_ACCUMULATE_SNIPPET
            val uniformAlpha = !shaded && key.uniformAlpha
            val path = buildString {
                append(if (mesh) "model/mesh/" else "model/")
                if (key.encoding != SceneEncoding.SRGB) append(key.encoding.name.lowercase()).append('/').append(key.attachments.name.lowercase()).append('/')
                if (!key.fog) append("clear/")
                if (key.layered) append("layered/")
                if (key.compact) append("compact/")
                if (key.sequential) append("sequential/")
                if (mesh && key.faceLighting) append("faces/")
                appendAnimation()
                if (key.pose == PoseLayout.ORIENTED) append("posed/")
                if (key.pose == PoseLayout.POSITIONS) append("displaced/")
                if (key.cull) append("cull/")
                if (uniformAlpha) append("uniform_alpha/") else if (key.textured) append("texture/")
                if (shaded && key.emission) append("emission/")
                if (key.masked) append("mask/")
                if (key.secondary) append("secondary/")
                if (key.tangents) append("tangent/")
                if (shaded) appendOptics()
                if (shaded && key.background != null) append("background/").append(key.background.name.lowercase()).append('/')
                if (shaded && key.environment) append("environment/")
                if (shaded && key.reflections) append("reflections/")
                if (shaded && key.worldBlocks) append("blocks/")
                if (shaded && key.sceneLights) append("scene_lights/")
                if (shaded && key.rim) append("rim/")
                if (shaded && key.lights) append("lights/")
                if (shaded && key.packing != null) append(key.packing.name.lowercase()).append('/')
                if (shaded && key.parallax) append("parallax/")
                for (slot in key.slots) append(slot.name.lowercase()).append("_map/")
                append(key.shading.name.lowercase()).append('/').append(name)
            }
            withLocation(ShaderAssets.id(path))
            withVertexShader(if (mesh) meshShader else shader)
            withFragmentShader(shader)
            if (key.encoding != SceneEncoding.SRGB) key.encoding.configure(this)
            primitives()
            withCull(key.cull)
            if (key.compact) withShaderDefine("POSITION_NORMAL")
            if (mesh) {
                withBindGroupLayout(geometry)
                if (key.sequential) {
                    withShaderDefine("SEQUENTIAL")
                    withShaderDefine("MAX_VERTICES", SequentialMeshlets.MAX_VERTICES)
                    withShaderDefine("MAX_TRIANGLES", SequentialMeshlets.MAX_TRIANGLES)
                    if (key.faceLighting) {
                        withShaderDefine("FACE_LIGHTING")
                        withShaderDefine("SOURCE_TEXEL", SequentialMeshlets.SOURCE_TEXEL)
                        withShaderDefine("FACE_TEXELS", SequentialMeshlets.FACE_TEXELS)
                    }
                } else {
                    withShaderDefine("MAX_VERTICES", IndexedMeshlets.MAX_VERTICES)
                    withShaderDefine("MAX_TRIANGLES", IndexedMeshlets.MAX_TRIANGLES)
                }
            } else {
                withVertexBinding(0, if (key.compact) CompactVertexFormat.format else DefaultVertexFormat.POSITION_TEX_COLOR_NORMAL)
                withVertexBinding(1, ModelLayouts.transforms)
                if (key.layered) {
                    withVertexBinding(2, ModelLayouts.materialFactors)
                    withShaderDefine("MATERIAL_LAYERS")
                }
            }
            animate(shaded)
            if (key.pose != null) {
                withShaderDefine("POSE_WIDTH", GpuPoseCache.WIDTH)
                withBindGroupLayout(ModelLayouts.posedPositions)
                if (key.pose == PoseLayout.POSITIONS) withShaderDefine("POSE_POSITIONS_ONLY")
                else if (shaded) withBindGroupLayout(ModelLayouts.posedNormals)
            }
            withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
            if (uniformAlpha) {
                withShaderDefine("UNIFORM_ALPHA")
            } else if (key.textured) {
                withBindGroupLayout(BindGroupLayouts.SAMPLER0)
                withShaderDefine("TEXTURED")
            }
            if (key.masked) withShaderDefine("MASKED")
            if (shaded) {
                if (key.emission) {
                    withBindGroupLayout(ModelLayouts.emissionLayer)
                    withShaderDefine("EMISSION_LAYER")
                }
                if (key.fog) withBindGroupLayout(BindGroupLayouts.FOG) else withShaderDefine("NO_FOG")
                withBindGroupLayout(BindGroupLayouts.LIGHTING)
                withBindGroupLayout(BindGroupLayouts.SAMPLER2)
                if (key.secondary) {
                    withBindGroupLayout(ModelLayouts.secondary)
                    withShaderDefine("SECONDARY_UV")
                }
                if (key.tangents) {
                    withBindGroupLayout(if (key.pose == PoseLayout.ORIENTED) ModelLayouts.posedTangents else ModelLayouts.tangents)
                    withShaderDefine("TANGENTS")
                }
                for ([index, slot] in key.slots.withIndex()) withShaderDefine(slot.name + "_MAP", index)
                if (key.lights) {
                    withBindGroupLayout(ModelLayouts.modelLights)
                    withShaderDefine("MODEL_LIGHTS")
                }
                if (key.sceneLights) {
                    withBindGroupLayout(ModelLayouts.sceneLights)
                    withShaderDefine("SCENE_LIGHTS")
                }
                if (key.shading != Shading.TOON && key.slots.isNotEmpty()) {
                    withShaderDefine("SURFACE_MAPS", key.slots.size)
                }
                when (key.shading) {
                    Shading.LINEAR_UNLIT -> withShaderDefine("VERTEX_LIGHT").withShaderDefine("LINEAR_UNLIT")
                    Shading.VERTEX -> withShaderDefine("VERTEX_LIGHT")
                    Shading.PBR -> {
                        withBindGroupLayout(surface)
                        withShaderDefine("PBR")
                        if (key.environment) {
                            withBindGroupLayout(ModelLayouts.environment)
                            if (key.sheen) withBindGroupLayout(ModelLayouts.cloth)
                            withShaderDefine("IMAGE_BASED_LIGHTING")
                        }
                        if (key.reflections) {
                            withBindGroupLayout(ModelLayouts.worldReflections)
                            withShaderDefine("WORLD_REFLECTIONS")
                        }
                        if (key.worldBlocks) {
                            withBindGroupLayout(ModelLayouts.worldBlocks)
                            withBindGroupLayout(ModelLayouts.blockAtlas)
                            withShaderDefine("WORLD_BLOCKS")
                        }
                        opticalInputs()
                        key.background?.let { layer ->
                            withBindGroupLayout(ModelLayouts.sceneColor)
                            withShaderDefine("SCENE_COLOR")
                            if (layer != Refraction.SINGLE) {
                                withBindGroupLayout(ModelLayouts.layerDepth)
                                withShaderDefine("REFRACTION_" + layer.name)
                                if (layer == Refraction.MIDDLE) withBindGroupLayout(ModelLayouts.closerDepth)
                            }
                        }
                        if (key.parallax) withShaderDefine("PARALLAX")
                    }
                    Shading.MTOON -> {
                        withBindGroupLayout(surface).withShaderDefine("MTOON")
                        if (key.rim) withShaderDefine("MTOON_RIM")
                    }
                    Shading.TOON -> withBindGroupLayout(surface).withShaderDefine("TOON")
                    Shading.FRAGMENT -> Unit
                }
            }
            if (snippet != null) {
                withSnippet(snippet)
            } else {
                withBindGroupLayout(BindGroupLayouts.PROJECTION)
                withColorTargetState(if (blend) ColorTargetState(BlendFunction.TRANSLUCENT) else ColorTargetState.DEFAULT)
                withDepthStencilState(DepthStencilState(DepthStencilState.DEFAULT.depthTest(), !blend))
                key.attachments.define(this)
                if (blendCoverage) withShaderDefine("TRANSLUCENT")
            }
        }.build().also { if (mesh) MeshShaderCompiler.register(it) }
}
