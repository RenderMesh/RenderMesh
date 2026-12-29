package io.github.micheanl.rendermesh.render.draw

import com.mojang.blaze3d.pipeline.RenderPipeline
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.buffers.GpuBufferSlice
import com.mojang.renderpearl.api.commands.RenderPass
import com.mojang.renderpearl.api.textures.FilterMode
import com.mojang.renderpearl.api.textures.GpuTextureView
import io.github.micheanl.rendermesh.render.backend.vulkan.drawMeshTasks
import io.github.micheanl.rendermesh.render.lighting.EnvironmentMap
import io.github.micheanl.rendermesh.render.lighting.GpuSceneLights
import io.github.micheanl.rendermesh.render.lighting.WorldRadiance
import io.github.micheanl.rendermesh.render.pipeline.Refraction
import io.github.micheanl.rendermesh.render.pipeline.SceneTarget
import io.github.micheanl.rendermesh.scene.InstanceStream
import io.github.micheanl.rendermesh.scene.ModelBatch
import net.minecraft.client.renderer.oit.OitStage

internal class ModelPass(
    private val batches: List<ModelBatch>, private val stream: InstanceStream, private val lights: GpuSceneLights,
) {
    var environment: EnvironmentMap? = null
    var world: WorldRadiance? = null

    fun draw(
        pass: RenderPass, transparent: Boolean, stage: OitStage?, lightmap: GpuTextureView, projection: GpuBufferSlice?,
        refractive: Boolean = false, sceneColor: GpuTextureView? = null, layer: RefractionLayer? = null,
        target: SceneTarget? = null,
    ) {
        if (stream.visibleCount == 0) return
        val blended = transparent && stage == null || refractive && sceneColor == null
        val sorted = blended && stream.sorted.isNotEmpty() && when {
            !transparent -> stream.sortGlass
            refractive -> true
            else -> stream.sortTranslucent
        }
        val shaded = stage == null || stage == OitStage.ACCUMULATE
        val sky = if (shaded) environment else null
        val live = if (shaded && sky == null) world else null
        var bound: RenderPipeline? = null
        var transform: GpuBufferSlice? = null
        val total = if (sorted) stream.sorted.size else batches.size
        for (i in 0 until total) {
            val instance = if (sorted) stream.sorted[i] else null
            val batch = instance?.model ?: batches[i]
            val mesh = batch.mesh
            val draws = batch.draws.ranges(transparent, shaded, refractive)
            if (batch.count == 0 || draws.isEmpty()) continue
            val first = instance?.firstInstance ?: batch.firstInstance
            val size = if (sorted) 1 else batch.count
            val layers = batch.draws.layers
            val groups = mesh.meshlets?.buffer
            val useMesh = batch.useMesh && !blended && groups != null &&
                !(shaded && lights.active && mesh.meshlets.faceLighting)
            val pose = batch.cachedPose
            val skin = mesh.skin?.takeIf { pose == null && it.active }
            for (j in draws.indices) {
                val draw = draws[j]
                val material = draw.surface
                val morphs = mesh.morphs?.takeIf { pose == null && it.affects(draw.morphs) }
                val geometry = when {
                    layers != null -> material.rigid.layered
                    skin != null -> material.animated
                    else -> material.rigid
                }
                val basePipeline = when {
                    pose == null -> geometry.withMorphs(morphs)
                    pose.positionsOnly -> geometry.displaced
                    else -> geometry.posed
                }
                val lit = if (shaded && !batch.fogged) basePipeline.withoutFog else basePipeline
                val color = if (sceneColor == null) lit else lit.withBackground(layer?.stage ?: Refraction.SINGLE)
                val environment = when {
                    live?.reflections == true -> color.withEnvironment.withReflections
                    sky != null || live != null -> color.withEnvironment
                    else -> color
                }
                val terrain = if (live?.blocks != null) environment.withWorldBlocks else environment
                val pipelines = (if (shaded && lights.active && material.lit) terrain.withSceneLights else terrain).output(target)
                val pipeline = when {
                    blended && !transparent -> pipelines.glass
                    blended -> pipelines.translucent
                    stage != null -> (if (useMesh) pipelines.meshOit else pipelines.oit).getValue(stage)
                    useMesh -> pipelines.meshSolid
                    else -> pipelines.solid
                }
                val changed = bound !== pipeline
                if (changed) {
                    pass.setPipeline(RenderSystem.getCompiledPipeline(pipeline, pass.activeSubpass()))
                    RenderSystem.bindDefaultUniforms(pass)
                    if (projection != null) pass.setUniform("Projection", projection)
                    if (shaded) {
                        pass.setUniform("Sampler2", lightmap, RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR))
                        if (pipelines.environment) {
                            sky?.bind(pass, pipelines.sheen)
                            live?.bind(pass, pipelines.sheen)
                        }
                        if (pipelines.sceneLights) lights.bind(pass)
                        if (sceneColor != null) {
                            val sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR, sceneColor.mipLevels() > 1)
                            pass.setUniform("SceneColor", sceneColor, sampler)
                            layer?.bind(pass)
                        }
                    }
                    if (useMesh) pass.setUniform("InstanceRows", stream.buffer.buffer())
                    else if (stream.baseInstance) pass.setVertexBuffer(1, stream.buffer)
                    bound = pipeline
                }
                if (changed || j == 0) {
                    if (useMesh) {
                        pass.setUniform("PackedVertices", mesh.vertices.buffer())
                        pass.setUniform("Meshlets", groups)
                    } else {
                        pass.setVertexBuffer(0, mesh.vertices)
                        layers?.let { pass.setVertexBuffer(2, it.factors) }
                        if (!stream.baseInstance) {
                            val stride = InstanceStream.STRIDE.toLong()
                            pass.setVertexBuffer(1, stream.buffer.slice(first * stride, size * stride))
                        }
                        mesh.indices?.let { pass.setIndexBuffer(it, mesh.indexType) }
                    }
                    if (shaded) {
                        if (pipelines.lights) mesh.lights?.bind(pass)
                        if (pipelines.secondary) pass.setUniform("SecondaryUv", requireNotNull(mesh.secondaryUv))
                        if (pipelines.tangents && (pose == null || pose.positionsOnly)) {
                            pass.setUniform("Tangents", requireNotNull(mesh.tangents))
                        }
                    }
                    skin?.bind(pass)
                    pose?.bind(pass, shaded, pipelines.tangents)
                    morphs?.bind(pass, shaded)
                    mesh.dynamic?.bind(pass)
                }
                val uniform = material.transform.uniform
                if (changed || transform !== uniform) {
                    pass.setUniform("DynamicTransforms", uniform)
                    transform = uniform
                }
                if (shaded || material.uniformAlpha == null) {
                    (layers?.view ?: material.view)?.let { pass.setUniform("Sampler0", it, material.sampler) }
                }
                if (shaded) material.bindSurface(pass)
                val base = if (stream.baseInstance) first else 0
                when {
                    layers != null && size > 1 -> checkNotNull(batch.draws.commands).draw(pass, size, base)
                    useMesh -> pass.drawMeshTasks(draw.groupsX, size, draw.groupsZ)
                    mesh.indices == null -> pass.draw(draw.size, size, draw.first, base)
                    else -> pass.drawIndexed(draw.size, size, draw.first, 0, base)
                }
            }
        }
    }
}
