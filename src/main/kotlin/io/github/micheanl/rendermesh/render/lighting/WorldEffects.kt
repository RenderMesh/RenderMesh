package io.github.micheanl.rendermesh.render.lighting

import com.mojang.blaze3d.pipeline.RenderPipeline
import io.github.micheanl.rendermesh.compat.AetheriumShadows
import io.github.micheanl.rendermesh.compat.IrisShadows
import io.github.micheanl.rendermesh.render.pipeline.SceneTarget
import io.github.micheanl.rendermesh.render.pipeline.SceneEncoding
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.GpuFormat
import com.mojang.renderpearl.api.commands.CommandEncoder
import com.mojang.renderpearl.api.pipeline.BindGroupLayout
import com.mojang.renderpearl.api.pipeline.BlendFactor
import com.mojang.renderpearl.api.pipeline.BlendFunction
import com.mojang.renderpearl.api.pipeline.ColorTargetState
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology
import com.mojang.renderpearl.api.pipeline.RenderPassLayout
import com.mojang.renderpearl.api.pipeline.UniformType
import com.mojang.renderpearl.api.textures.AddressMode
import com.mojang.renderpearl.api.textures.FilterMode
import io.github.micheanl.rendermesh.ffm.SkyPlan
import io.github.micheanl.rendermesh.render.pipeline.ModelLayouts
import io.github.micheanl.rendermesh.render.pipeline.ShaderAssets
import java.util.Optional

internal class WorldEffects(private val frame: WorldFrame) {
    fun draw(
        encoder: CommandEncoder, target: SceneTarget, lights: GpuSceneLights?, emitters: WorldEmitters?,
        plan: SkyPlan, blocks: WorldBlocks?,
    ) {
        val pipelines = variants.getValue(target.encoding)
        val glow = frame.glowMap
        val halo = plan.glow
        val field = if (lights != null || emitters != null) frame.lighting() else null
        val color = target.color
        val depth = target.depth
        val cache = RenderSystem.getSamplerCache()
        val nearest = cache.getClampToEdge(FilterMode.NEAREST)
        val filtered = cache.getSampler(AddressMode.CLAMP_TO_EDGE, AddressMode.CLAMP_TO_EDGE, FilterMode.LINEAR, FilterMode.LINEAR, true)
        val data = plan.lightConstants
        if (field != null) {
            val shadowed = target.encoding != SceneEncoding.SRGB && (IrisShadows.submitted || AetheriumShadows.submitted)
            val shader = pipelines.lighting(plan.lightPipeline, shadowed)
            val output = if (plan.storeLighting) {
                encoder.createRenderPass({ "Light world surfaces" }, historyLayout, field, frame.nextLighting())
            } else {
                encoder.createRenderPass({ "Light world surfaces" }, WorldFrame.hdr, field, Optional.empty())
            }
            output.use { pass ->
                pass.setPipeline(RenderSystem.getCompiledPipeline(shader, pass.activeSubpass()))
                frame.bind(pass)
                pass.setUniform("SceneDepth", depth, nearest)
                if (plan.storeLighting) {
                    val history = if (plan.previousLighting) frame.previousLighting else frame.view
                    pass.setUniform("PreviousEmission", history, nearest)
                }
                lights?.bind(pass)
                emitters?.bind(pass)
                blocks?.bind(pass, false)
                pass.pushConstants(data)
                pass.draw(3, 1, 0, 0)
            }
        }
        val shader = when {
            field == null -> pipelines.glare
            halo -> pipelines.composite
            else -> pipelines.surfaces
        }
        encoder.createRenderPass({ "Apply world lighting" }, target.colorLayout, color, Optional.empty()).use { pass ->
            pass.setPipeline(RenderSystem.getCompiledPipeline(shader, pass.activeSubpass()))
            frame.bind(pass)
            if (field != null) {
                pass.setUniform("WorldLight", field, nearest)
                pass.setUniform("SceneDepth", depth, nearest)
            }
            if (halo) pass.setUniform("Glow", checkNotNull(glow), filtered)
            pass.pushConstants(data.rewind())
            pass.draw(3, 1, 0, 0)
        }
    }

    companion object {
        private const val BYTES = 96
        private val mix = BlendFunction(BlendFactor.ONE, BlendFactor.ONE_MINUS_SRC_ALPHA, BlendFactor.ZERO, BlendFactor.ONE)
        private val historyLayout = RenderPassLayout.builder("World illumination with history").apply {
            val field = withAttachment(GpuFormat.RGBA16_FLOAT)
            val history = withAttachment(GpuFormat.RGBA32_FLOAT)
            withSubpass("Light surfaces").withColorAttachment(field).withColorAttachment(history)
        }.build()
        private val variants = SceneEncoding.entries.associateWith(::Pipelines)
    }

    private class Pipelines(private val encoding: SceneEncoding) {
        private val lighting = arrayOfNulls<RenderPipeline>(36)

        fun lighting(index: Int, shadowed: Boolean): RenderPipeline {
            val key = index + if (shadowed) 18 else 0
            lighting[key]?.let { return it }
            val mode = index / 2
            val variant = mode - 1
            return pipeline(
                apply = false,
                shadowed = shadowed,
                lights = mode == 0 || variant and 1 != 0,
                glow = mode != 0,
                blocks = index and 1 != 0,
                shared = mode != 0 && variant and 2 != 0,
                history = mode != 0 && variant and 4 != 0,
            ).also { lighting[key] = it }
        }
        val surfaces = pipeline(true, true, false)
        val glare = pipeline(true, false, true)
        val composite = pipeline(true, true, true)

        private fun pipeline(
            apply: Boolean, lights: Boolean, glow: Boolean, blocks: Boolean = false, shared: Boolean = false, history: Boolean = false, shadowed: Boolean = false,
        ) = RenderPipeline.builder().apply {
            val program = if (apply) "world_blend" else "world_light"
            withLocation(ShaderAssets.id("$program/$lights/$glow/$blocks/$shared/$history/$shadowed/${encoding.name.lowercase()}"))
            encoding.configure(this)
            if (shadowed) withShaderDefine("PACK_SHADOWS")
            withVertexShader(ShaderAssets.id("core/fullscreen"))
            withFragmentShader(ShaderAssets.id("core/$program"))
            withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
            withCull(false)
            withPushConstantSize(BYTES)
            withBindGroupLayout(BindGroupLayout.builder().apply {
                withUniform("WorldFrame", UniformType.COMBINED_IMAGE_SAMPLER)
                if (!apply || lights) withUniform("SceneDepth", UniformType.COMBINED_IMAGE_SAMPLER)
                if (apply && lights) withUniform("WorldLight", UniformType.COMBINED_IMAGE_SAMPLER)
                if (glow && apply) withUniform("Glow", UniformType.COMBINED_IMAGE_SAMPLER)
                if (history) withUniform("PreviousEmission", UniformType.COMBINED_IMAGE_SAMPLER)
                if (glow && !apply) {
                    withUniform("EmissionProfiles", UniformType.TEXEL_BUFFER, GpuFormat.RGBA32_FLOAT)
                    withUniform("EmittingInstances", UniformType.TEXEL_BUFFER, GpuFormat.RGBA32_FLOAT)
                }
            }.build())
            if (lights) {
                withShaderDefine(if (apply) "WORLD_LIGHT" else "SCENE_LIGHTS")
                if (!apply) withBindGroupLayout(ModelLayouts.sceneLights)
            }
            if (glow) withShaderDefine(if (apply) "GLOW" else "SURFACE_EMISSION")
            if (shared) withShaderDefine("SHARED_PROFILE")
            if (blocks) {
                withShaderDefine("WORLD_BLOCKS")
                withBindGroupLayout(ModelLayouts.worldBlocks)
            }
            if (history) {
                withShaderDefine("EMISSION_HISTORY")
                withColorTargetStates(0, 1) { ColorTargetState.DEFAULT }
            } else {
                withColorTargetState(if (apply) ColorTargetState(Optional.of(mix), ColorTargetState.WRITE_COLOR) else ColorTargetState.DEFAULT)
            }
        }.build()
    }
}
