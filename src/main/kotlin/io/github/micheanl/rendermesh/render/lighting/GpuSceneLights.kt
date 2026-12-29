package io.github.micheanl.rendermesh.render.lighting

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.GpuFormat
import com.mojang.renderpearl.api.commands.RenderPass
import com.mojang.renderpearl.api.textures.FilterMode
import io.github.micheanl.rendermesh.ffm.InstancePlan
import io.github.micheanl.rendermesh.ffm.LightPlan
import io.github.micheanl.rendermesh.ffm.SkyPlan
import io.github.micheanl.rendermesh.render.resource.UploadStream
import io.github.micheanl.rendermesh.scene.ModelBatch

internal class GpuSceneLights(
    private val lights: SceneLights, batches: List<ModelBatch>, instances: InstancePlan,
) : AutoCloseable {
    val depth = DepthPass(batches, instances)
    private val atlas = ShadowAtlas(depth)
    private val stream = UploadStream.texels("Scene lights")
    private var plan: LightPlan? = null
    var active = false
        private set
    val affectsWorld get() = active && checkNotNull(plan).affectsWorld

    fun prepare(x: Double, y: Double, z: Double, sky: SkyPlan? = null) {
        if (lights.size == 0 && (sky?.lights ?: 0) == 0) {
            if (plan != null) close()
            return
        }
        val frame = plan ?: LightPlan().also { plan = it }
        frame.begin(lights.size, sky)
        for (i in lights.entries.indices) frame.add(lights.entries[i])
        val info = RenderSystem.getDevice().deviceInfo
        val limits = info.limits()
        val data = frame.execute(x, y, z, lights.viewDistance, info.isZZeroToOne, lights.shadowResolution,
            limits.maxTextureSizeForFormat(GpuFormat.D32_FLOAT), limits.maxTexelBufferElements())
        active = data.hasRemaining()
        if (!active) return
        atlas.prepare(frame)
        if (atlas.filter != null) data.putFloat(8, -frame.columns.toFloat())
        stream.upload(data)
    }

    fun bind(pass: RenderPass) {
        pass.setUniform("SceneLights", stream.current)
        val sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST)
        pass.setUniform("ShadowAtlas", atlas.view, sampler)
        pass.setUniform("ShadowFilter", atlas.filter ?: atlas.view, sampler)
    }

    override fun close() {
        val previous = plan
        plan = null
        active = false
        previous.use { stream.use { atlas.close() } }
    }
}
